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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.repsy.os.generated.model.StorageMigrationInfo;
import io.repsy.os.generated.model.StorageMigrationRun;
import io.repsy.os.generated.model.StorageMigrationState;
import io.repsy.os.shared.storage.services.StorageMigrationService;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

/** RPS-2970: the {@code migrate-storage} command exits with 0 only after a completed run. */
@DisplayName("Storage migration command")
class StorageMigrationCommandTest {

  private final StorageMigrationService service = mock(StorageMigrationService.class);
  private final StorageMigrationCommand command = new StorageMigrationCommand(this.service);

  private static StorageMigrationInfo infoOf(final StorageMigrationState state) {
    return new StorageMigrationInfo()
        .available(true)
        .running(false)
        .target("repsy-cloud")
        .migration(
            new StorageMigrationRun()
                .id(UUID.randomUUID())
                .state(state)
                .copiedObjects(3L)
                .copiedBytes(30L)
                .unchangedObjects(0L)
                .deletedObjects(0L)
                .skippedObjects(0L)
                .failedObjects(0L));
  }

  private int exitCodeAfterRun() {
    this.command.run(new DefaultApplicationArguments());

    return this.command.getExitCode();
  }

  @Test
  @DisplayName("exits with 0 after a completed run")
  void exitsWithZeroAfterACompletedRun() {
    when(this.service.runNow()).thenReturn(infoOf(StorageMigrationState.COMPLETED));

    assertThat(this.exitCodeAfterRun()).isZero();
  }

  @Test
  @DisplayName("fails when the run failed, stopped or never ran")
  void failsWhenTheRunDidNotComplete() {
    when(this.service.runNow()).thenReturn(infoOf(StorageMigrationState.FAILED));
    assertThat(this.exitCodeAfterRun()).isEqualTo(1);

    when(this.service.runNow()).thenReturn(infoOf(StorageMigrationState.STOPPED));
    assertThat(this.exitCodeAfterRun()).isEqualTo(1);

    when(this.service.runNow()).thenReturn(new StorageMigrationInfo().available(false));
    assertThat(this.exitCodeAfterRun()).isEqualTo(1);
  }

  @Test
  @DisplayName("fails when the migration cannot start")
  void failsWhenTheMigrationCannotStart() {
    when(this.service.runNow()).thenThrow(new IllegalStateException("unavailable"));

    assertThat(this.exitCodeAfterRun()).isEqualTo(1);
    assertThat(this.command.getExitCode()).isEqualTo(1);
  }
}
