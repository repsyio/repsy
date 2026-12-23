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
package io.repsy.os.shared.storage.listeners;

import io.repsy.os.shared.repo.events.RepoDeletedEvent;
import io.repsy.os.shared.storage.services.RepoStorageKeyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Schedules the crypto-shredding of a deleted repository (RPS-2952): its keys are deleted once its
 * trash window is over, never at the delete itself, so what is in the trash stays readable until
 * then.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class RepoStorageKeyListener {

  private final RepoStorageKeyService repoStorageKeyService;

  /** Must not fail the delete: a failure is logged, and the keys stay. */
  @EventListener
  public void onRepoDeleted(final RepoDeletedEvent event) {
    try {
      this.repoStorageKeyService.scheduleShred(event.repoId());
    } catch (final RuntimeException e) {
      log.warn(
          "The storage keys of deleted repository {} are not scheduled for shredding: {}",
          event.repoId(),
          e.getMessage(),
          e);
    }
  }
}
