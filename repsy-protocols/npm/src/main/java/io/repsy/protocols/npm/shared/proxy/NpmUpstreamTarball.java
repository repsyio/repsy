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
package io.repsy.protocols.npm.shared.proxy;

import java.io.InputStream;

/**
 * A tarball of an upstream.
 *
 * @param content The body, which fails at its end when it does not match the checksum of its
 *     version; to be closed by the caller
 * @param length The length of the body, negative when it is not known
 * @param checked Whether its version has a checksum; a tarball without one must not be cached
 */
public record NpmUpstreamTarball(InputStream content, long length, boolean checked) {}
