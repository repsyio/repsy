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

import io.repsy.libs.proxy.http.GuardedHttpClientProvider;
import io.repsy.libs.proxy.http.OutboundUrlValidator;
import io.repsy.libs.proxy.upstream.UpstreamClient;
import io.repsy.protocols.cargo.shared.proxy.CargoUpstreamClient;
import io.repsy.protocols.docker.shared.proxy.DockerUpstreamClient;
import io.repsy.protocols.golang.shared.proxy.GoUpstreamClient;
import io.repsy.protocols.helm.shared.proxy.HelmUpstreamClient;
import io.repsy.protocols.npm.shared.proxy.NpmUpstreamClient;
import io.repsy.protocols.nuget.shared.proxy.NuGetUpstreamClient;
import io.repsy.protocols.pypi.shared.proxy.PypiUpstreamClient;
import io.repsy.protocols.ruby.shared.proxy.RubyUpstreamClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

/** The shared upstream clients with the settings of this installation. */
@Configuration
@EnableConfigurationProperties(ProxyProperties.class)
public class ProxyConfig {

  @Bean
  OutboundUrlValidator outboundUrlValidator(final ProxyProperties properties) {
    return new OutboundUrlValidator(properties.allowedHosts());
  }

  @Bean
  GuardedHttpClientProvider guardedHttpClientProvider(
      final OutboundUrlValidator outboundUrlValidator) {
    return new GuardedHttpClientProvider(outboundUrlValidator);
  }

  @Bean
  UpstreamClient upstreamClient(final GuardedHttpClientProvider httpClients) {
    return new UpstreamClient(httpClients);
  }

  @Bean
  DockerUpstreamClient dockerUpstreamClient(
      final GuardedHttpClientProvider httpClients, final ObjectMapper objectMapper) {
    return new DockerUpstreamClient(httpClients, objectMapper);
  }

  @Bean
  GoUpstreamClient goUpstreamClient(final UpstreamClient upstreamClient) {
    return new GoUpstreamClient(upstreamClient);
  }

  @Bean
  HelmUpstreamClient helmUpstreamClient(final UpstreamClient upstreamClient) {
    return new HelmUpstreamClient(upstreamClient);
  }

  @Bean
  NpmUpstreamClient npmUpstreamClient(
      final UpstreamClient upstreamClient, final ObjectMapper objectMapper) {
    return new NpmUpstreamClient(upstreamClient, objectMapper);
  }

  @Bean
  NuGetUpstreamClient nuGetUpstreamClient(
      final UpstreamClient upstreamClient, final ObjectMapper objectMapper) {
    return new NuGetUpstreamClient(upstreamClient, objectMapper);
  }

  @Bean
  CargoUpstreamClient cargoUpstreamClient(
      final UpstreamClient upstreamClient, final ObjectMapper objectMapper) {
    return new CargoUpstreamClient(upstreamClient, objectMapper);
  }

  @Bean
  PypiUpstreamClient pypiUpstreamClient(
      final UpstreamClient upstreamClient, final ObjectMapper objectMapper) {
    return new PypiUpstreamClient(upstreamClient, objectMapper);
  }

  @Bean
  RubyUpstreamClient rubyUpstreamClient(final UpstreamClient upstreamClient) {
    return new RubyUpstreamClient(upstreamClient);
  }
}
