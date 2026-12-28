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
package io.repsy.protocols.docker.shared.proxy;

import java.io.InputStream;

/**
 * A blob an upstream is sending (RPS-2991).
 *
 * @param content Checked against the digest while it is read; closed by whoever got the blob
 * @param length The length the upstream announced, negative when it did not
 */
public record UpstreamBlob(InputStream content, long length) {}
