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
package io.repsy.scanner.trivy.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The SBOM a scan makes (RPS-2813).
 *
 * @param maxBytes the largest SBOM kept; a larger one is dropped and reported as {@code
 *     sbomTooLarge}, and the scan still completes
 */
@ConfigurationProperties(prefix = "scanner.sbom")
public record SbomProperties(@DefaultValue("52428800") long maxBytes) {}
