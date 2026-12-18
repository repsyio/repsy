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
package io.repsy.os.shared.sso.tasks;

import io.repsy.os.shared.sso.entities.SsoConnection;
import io.repsy.os.shared.sso.repositories.SsoConnectionRepository;
import io.repsy.os.shared.sso.services.SsoConnectionService;
import io.repsy.os.shared.sso.services.SsoSamlMetadataService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Reads the IdP of a SAML connection with a metadata URL again every day (RPS-2932), so a rolled
 * IdP certificate is taken without an administrator. A failure keeps the stored IdP and is logged.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SsoSamlMetadataRefreshTask {

  private final SsoConnectionRepository connectionRepository;
  private final SsoSamlMetadataService metadataService;
  private final SsoConnectionService connectionService;

  @Scheduled(cron = "${repsy.sso.saml.metadata-refresh-cron:0 17 3 * * *}")
  public void refresh() {

    final var url =
        this.connectionRepository
            .findFirstBy()
            .map(SsoConnection::getIdpMetadataUrl)
            .filter(found -> !found.isBlank());

    if (url.isEmpty()) {
      return;
    }

    try {
      this.connectionService.applyMetadata(url.get(), this.metadataService.fetch(url.get()));
    } catch (final RuntimeException e) {
      log.warn(
          "The SAML metadata of the SSO connection could not be refreshed: {}", e.getMessage());
    }
  }
}
