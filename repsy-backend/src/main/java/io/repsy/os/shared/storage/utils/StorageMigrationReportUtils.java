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
package io.repsy.os.shared.storage.utils;

import io.repsy.os.generated.model.StorageMigrationMode;
import io.repsy.os.generated.model.StorageMigrationPart;
import io.repsy.os.generated.model.StorageMigrationPartState;
import io.repsy.os.generated.model.StorageMigrationRun;
import io.repsy.os.generated.model.StorageMigrationScope;
import io.repsy.os.generated.model.StorageMigrationState;
import io.repsy.os.shared.storage.entities.StorageMigration;
import io.repsy.os.shared.storage.entities.StorageMigrationProgress;
import java.util.List;
import java.util.Objects;
import java.util.function.ToLongFunction;

/** The report of the migration to encrypted storage (RPS-2970): counts and bytes per part. */
public final class StorageMigrationReportUtils {

  private StorageMigrationReportUtils() {}

  public static StorageMigrationRun toRun(
      final StorageMigration run, final List<StorageMigrationProgress> parts) {
    final var items = parts.stream().map(StorageMigrationReportUtils::toPart).toList();

    return new StorageMigrationRun()
        .id(run.getId())
        .mode(StorageMigrationMode.fromValue(run.getMode().name()))
        .state(StorageMigrationState.fromValue(run.getState().name()))
        .since(run.getSince())
        .startedAt(run.getStartedAt())
        .finishedAt(run.getFinishedAt())
        .copiedObjects(sum(parts, StorageMigrationProgress::getCopiedObjects))
        .copiedBytes(sum(parts, StorageMigrationProgress::getCopiedBytes))
        .unchangedObjects(sum(parts, StorageMigrationProgress::getUnchangedObjects))
        .deletedObjects(sum(parts, StorageMigrationProgress::getDeletedObjects))
        .skippedObjects(sum(parts, StorageMigrationProgress::getSkippedObjects))
        .failedObjects(sum(parts, StorageMigrationProgress::getFailedObjects))
        .parts(items);
  }

  private static StorageMigrationPart toPart(final StorageMigrationProgress part) {
    return new StorageMigrationPart()
        .scope(StorageMigrationScope.fromValue(part.getScope().name()))
        .repoType(part.getRepoType())
        .repoName(part.getRepoName())
        .state(StorageMigrationPartState.fromValue(part.getState().name()))
        .copiedObjects(part.getCopiedObjects())
        .copiedBytes(part.getCopiedBytes())
        .unchangedObjects(part.getUnchangedObjects())
        .deletedObjects(part.getDeletedObjects())
        .skippedObjects(part.getSkippedObjects())
        .failedObjects(part.getFailedObjects())
        .error(part.getError())
        .startedAt(part.getStartedAt())
        .finishedAt(part.getFinishedAt());
  }

  /** One line for the log and the command: the counts and bytes of the whole run. */
  public static String summary(final List<StorageMigrationProgress> parts) {
    return "%d objects (%d bytes) copied and verified, %d unchanged, %d deleted, %d skipped, %d failed"
        .formatted(
            sum(parts, StorageMigrationProgress::getCopiedObjects),
            sum(parts, StorageMigrationProgress::getCopiedBytes),
            sum(parts, StorageMigrationProgress::getUnchangedObjects),
            sum(parts, StorageMigrationProgress::getDeletedObjects),
            sum(parts, StorageMigrationProgress::getSkippedObjects),
            sum(parts, StorageMigrationProgress::getFailedObjects));
  }

  /** The counts and cursor a part saved, to go on from. */
  public static StorageMigrationCopyUtils.Tally tallyOf(final StorageMigrationProgress part) {
    return new StorageMigrationCopyUtils.Tally(
        part.getLastPath(),
        part.getCopiedObjects(),
        part.getCopiedBytes(),
        part.getUnchangedObjects(),
        part.getDeletedObjects(),
        part.getSkippedObjects(),
        part.getFailedObjects());
  }

  /** The repository name the strategies are called with; the trash has none. */
  public static String repoNameOf(final StorageMigrationProgress part) {
    return Objects.requireNonNullElse(part.getRepoName(), "");
  }

  private static long sum(
      final List<StorageMigrationProgress> parts,
      final ToLongFunction<StorageMigrationProgress> count) {
    return parts.stream().mapToLong(count).sum();
  }
}
