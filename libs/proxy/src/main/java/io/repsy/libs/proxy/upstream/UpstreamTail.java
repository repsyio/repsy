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

import org.jspecify.annotations.Nullable;

/**
 * The answer to a request for the end of a file (RPS-2998).
 *
 * @param file What the upstream sent
 * @param partial Whether it is the end only; an upstream may answer with the whole file instead
 * @param sha256 The SHA-256 of the whole file in base64, {@code null} when the upstream names none
 */
public record UpstreamTail(UpstreamFile file, boolean partial, @Nullable String sha256) {}
