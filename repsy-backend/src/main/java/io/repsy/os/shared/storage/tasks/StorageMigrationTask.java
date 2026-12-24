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

import io.repsy.os.shared.storage.services.StorageMigrationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Takes up the run of the migration to encrypted storage that a stop of the application interrupted
 * (RPS-2970), once the application is ready, like the rekeys of RPS-2952.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class StorageMigrationTask {

  private final StorageMigrationService storageMigrationService;

  @EventListener(ApplicationReadyEvent.class)
  public void onApplicationReady() {
    try {
      this.storageMigrationService.resumeInterrupted();
    } catch (final RuntimeException e) {
      log.warn("The storage migration cannot be taken up: {}", e.getMessage(), e);
    }
  }
}
