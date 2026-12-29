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

/**
 * One version of a gem for one platform, as the index of an upstream lists it.
 *
 * @param gemName The name of the gem
 * @param upstreamUrl The URL of the upstream whose index it is
 * @param fullName {@code <name>-<version>[-<platform>]}, the name of its files without an extension
 * @param digest {@code sha256:} and the hash in hex, {@code null} when the index has none
 */
public record RubyUpstreamGem(
    String gemName, String upstreamUrl, String fullName, @Nullable String digest) {}
