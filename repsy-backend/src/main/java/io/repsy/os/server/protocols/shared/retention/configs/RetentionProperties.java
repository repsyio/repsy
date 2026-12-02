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
package io.repsy.os.server.protocols.shared.retention.configs;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The bounds of the retention scheduler ({@code repsy.retention}).
 *
 * @param batchSize the most policies one pass runs
 * @param maxDeletionsPerRun the most versions one run of a policy deletes; the next run goes on
 * @param historyRetention how long the runs are kept
 */
@ConfigurationProperties(prefix = "repsy.retention")
public record RetentionProperties(
    @DefaultValue("20") int batchSize,
    @DefaultValue("500") int maxDeletionsPerRun,
    @DefaultValue("P90D") Duration historyRetention) {

  public RetentionProperties {
    if (batchSize < 1 || maxDeletionsPerRun < 1) {
      throw new IllegalArgumentException(
          "repsy.retention.batch-size and max-deletions-per-run must be at least 1");
    }
  }
}
