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
package io.repsy.os.shared.backup.controllers;

import static org.springframework.http.HttpHeaders.AUTHORIZATION;

import io.repsy.core.web.http.ResponseEntities;
import io.repsy.libs.multiport.annotations.RestApiPort;
import io.repsy.os.generated.model.DatabaseBackupInfo;
import io.repsy.os.shared.auth.PanelAuthHelper;
import io.repsy.os.shared.backup.services.DatabaseBackupService;
import io.repsy.os.shared.utils.MultiPortNames;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The database backup in the panel (RPS-2971): its state and the stored backups, and a backup on
 * demand. An ADMIN with a login only, like the key page.
 */
@RestApiPort(MultiPortNames.PORT_API)
@RestController
@RequiredArgsConstructor
public class DatabaseBackupController {

  private static final String ROOT = "/api/database-backups";

  private final PanelAuthHelper panelAuth;
  private final DatabaseBackupService databaseBackupService;

  @GetMapping(ROOT)
  public DatabaseBackupInfo getDatabaseBackups(
      @RequestHeader(AUTHORIZATION) final String authHeader) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    return this.databaseBackupService.getInfo();
  }

  @PostMapping(ROOT + "/actions/run")
  public ResponseEntity<Void> runDatabaseBackup(
      @RequestHeader(AUTHORIZATION) final String authHeader) {

    this.panelAuth.authenticateAdminLogin(authHeader);
    this.databaseBackupService.startBackup();

    return ResponseEntities.accepted(URI.create(ROOT));
  }
}
