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

import io.repsy.os.generated.model.StorageMigrationInfo;
import io.repsy.os.generated.model.StorageMigrationState;
import io.repsy.os.shared.storage.services.StorageMigrationService;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * The {@code migrate-storage} command (RPS-2970): {@code repsy.storage.migration.command=true}, set
 * by the image's {@code migrate-storage} argument. It runs the migration to encrypted storage in
 * the foreground until the run ends and logs the counts and bytes; then {@code RepsyApplication}
 * exits with this command's code: 0 when every object is copied and verified, 1 otherwise. Run it
 * while the server is stopped, right before the switch, so nothing is written meanwhile; the panel
 * runs the same migration in the background.
 */
@Component
@ConditionalOnProperty(name = StorageMigrationCommand.PROPERTY, havingValue = "true")
@Slf4j
public class StorageMigrationCommand implements ApplicationRunner, ExitCodeGenerator {

  /** The property the image's {@code migrate-storage} argument sets. */
  public static final String PROPERTY = "repsy.storage.migration.command";

  private final StorageMigrationService storageMigrationService;

  /** Failed until the migration ran to its end. */
  private final AtomicInteger exitCode = new AtomicInteger(1);

  public StorageMigrationCommand(final StorageMigrationService storageMigrationService) {
    this.storageMigrationService = storageMigrationService;
  }

  @Override
  public void run(final ApplicationArguments args) {
    this.exitCode.set(this.migrate());
  }

  @Override
  public int getExitCode() {
    return this.exitCode.get();
  }

  /** Runs the migration and answers the exit code. */
  int migrate() {
    try {
      return exitCodeOf(this.storageMigrationService.runNow());
    } catch (final RuntimeException e) {
      log.error("The storage migration did not run: {}", e.getMessage(), e);
      return 1;
    }
  }

  static int exitCodeOf(final StorageMigrationInfo info) {
    final var run = info.getMigration();

    if (run == null) {
      log.error("The storage migration did not run");
      return 1;
    }

    log.warn(
        "Storage migration {} to {}: {}. {} objects ({} bytes) copied and verified, {} unchanged,"
            + " {} deleted, {} skipped, {} failed",
        run.getId(),
        info.getTarget(),
        run.getState(),
        run.getCopiedObjects(),
        run.getCopiedBytes(),
        run.getUnchangedObjects(),
        run.getDeletedObjects(),
        run.getSkippedObjects(),
        run.getFailedObjects());

    return run.getState() == StorageMigrationState.COMPLETED ? 0 : 1;
  }
}
