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
package io.repsy.protocols.cargo.shared.proxy;

import org.jspecify.annotations.Nullable;

/**
 * A version in the index of an upstream.
 *
 * @param url The address of its {@code .crate}
 * @param digest The algorithm, a colon and the hash in hex, null when the index gives none
 */
public record CargoUpstreamCrate(String url, @Nullable String digest) {}
