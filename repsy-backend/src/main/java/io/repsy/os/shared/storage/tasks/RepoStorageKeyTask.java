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
package io.repsy.os.shared.storage.tasks;

import io.repsy.os.shared.storage.services.RepoStorageKeyService;
import io.repsy.os.shared.storage.services.RepoStorageRekeyService;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The background work of the repository keys (RPS-2952): takes up the rekeys a stop interrupted
 * once the application is ready, and every {@code repsy.storage.encryption.key-task.interval} (an
 * hour) takes up the ones that failed and shreds the keys of the repositories whose trash window is
 * over.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class RepoStorageKeyTask {

  private final RepoStorageRekeyService repoStorageRekeyService;
  private final RepoStorageKeyService repoStorageKeyService;

  @EventListener(ApplicationReadyEvent.class)
  public void onApplicationReady() {
    this.resumeRekeys();
  }

  @Scheduled(
      initialDelayString = "${repsy.storage.encryption.key-task.initial-delay:PT10M}",
      fixedDelayString = "${repsy.storage.encryption.key-task.interval:PT1H}")
  public void run() {
    this.resumeRekeys();

    try {
      final int shredded = this.repoStorageKeyService.shredDueKeys(Instant.now());

      if (shredded > 0) {
        log.info("Shredded the storage keys of {} deleted repositories", shredded);
      }
    } catch (final RuntimeException e) {
      log.warn("The shredding of storage keys failed: {}", e.getMessage(), e);
    }
  }

  private void resumeRekeys() {
    try {
      this.repoStorageRekeyService.resumeRekeys();
    } catch (final RuntimeException e) {
      log.warn("The rekeys cannot be taken up: {}", e.getMessage(), e);
    }
  }
}
