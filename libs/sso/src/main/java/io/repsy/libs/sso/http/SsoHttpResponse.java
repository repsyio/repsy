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

import org.jspecify.annotations.Nullable;

/**
 * An IdP's answer to a POST.
 *
 * @param status the HTTP status
 * @param contentType the {@code Content-Type} header, if any
 * @param body the body, UTF-8
 */
public record SsoHttpResponse(int status, @Nullable String contentType, String body) {}
