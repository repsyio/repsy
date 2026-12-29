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
package io.repsy.protocols.nuget.shared.proxy;

import java.util.List;

/**
 * The versions of a package and the upstream they come from. Everything else of the package is read
 * from that upstream too, so packages of the same id are never mixed.
 *
 * @param upstreamUrl The URL of the upstream
 * @param versions The normalized versions in lower case, in the order of the upstream
 */
public record NuGetUpstreamVersions(String upstreamUrl, List<String> versions) {}
