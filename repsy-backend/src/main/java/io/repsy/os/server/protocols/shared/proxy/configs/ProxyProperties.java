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
package io.repsy.os.server.protocols.shared.proxy.configs;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The proxy repositories (RPS-2977).
 *
 * @param allowedHosts the hosts an upstream may have on a private or loopback address, such as a
 *     registry on the network of this installation; every other upstream needs a public address
 * @param metadataTtl how long a cached file that changes upstream is served before it is asked for
 *     again: {@code maven-metadata.xml}, a literal {@code SNAPSHOT} file
 */
@ConfigurationProperties(prefix = "repsy.proxy")
public record ProxyProperties(
    @DefaultValue List<String> allowedHosts, @DefaultValue("PT15M") Duration metadataTtl) {}
