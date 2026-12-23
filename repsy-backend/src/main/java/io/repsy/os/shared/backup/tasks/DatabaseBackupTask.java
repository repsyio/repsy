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
package io.repsy.os.shared.backup.tasks;

import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.backup.services.DatabaseBackupService;
import io.repsy.os.shared.backup.services.DatabaseRestoreService;
import io.repsy.os.shared.storage.exceptions.StorageEncryptionNotReadyException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The scheduled database backup (RPS-2971): at {@code repsy.backup.cron}, and every {@code
 * repsy.backup.key-check-interval} when the newest backup is not under the master key in use (no
 * backup yet, or a rotated key), so the newest backup always opens with the current recovery file.
 * Records the restore a start made, once the application is ready.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class DatabaseBackupTask {

  private final DatabaseBackupService databaseBackupService;
  private final DatabaseRestoreService databaseRestoreService;
  private final AuditEventService auditEventService;

  @EventListener(ApplicationReadyEvent.class)
  public void onApplicationReady() {
    this.databaseRestoreService
        .restoredBackup()
        .ifPresent(
            backup ->
                this.auditEventService.record(
                    AuditActions.DATABASE_BACKUP_RESTORE,
                    AuditTarget.of(AuditTargetTypes.DATABASE_BACKUP, backup.name())));
  }

  @Scheduled(cron = "${repsy.backup.cron}")
  public void run() {
    if (this.databaseBackupService.isEnabled()) {
      this.databaseBackupService.backUpQuietly();
    }
  }

  @Scheduled(
      initialDelayString = "${repsy.backup.key-check-initial-delay:PT2M}",
      fixedDelayString = "${repsy.backup.key-check-interval}")
  public void checkKey() {
    if (!this.databaseBackupService.isEnabled()) {
      return;
    }

    try {
      if (!this.databaseBackupService.isNewestUnderCurrentKey()) {
        log.info("The newest database backup is not under the current master key: backing up");
        this.databaseBackupService.backUpQuietly();
      }
    } catch (final StorageEncryptionNotReadyException _) {
      log.debug("Database backup check skipped: the storage master key is not set up yet");
    } catch (final RuntimeException e) {
      log.warn("Database backup check failed: {}", e.getMessage());
    }
  }
}
