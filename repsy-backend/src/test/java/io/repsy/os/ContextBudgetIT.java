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
package io.repsy.os;

import static org.assertj.core.api.Assertions.assertThat;

import io.repsy.libs.testsupport.ContextCensus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Spring contexts of the integration tests (RPS-1353)")
class ContextBudgetIT {

  /**
   * Distinct context configurations the integration tests may use: the number there were when the
   * count was made over the whole suite (RPS-2780). Prefer sharing a context (the same
   * {@code @Import}s, properties and mock beans as an existing class) over raising it; raise it
   * only for a context that cannot be shared.
   */
  private static final int MAX_CONTEXTS = 51;

  @Test
  @DisplayName("the classes extending AbstractIT use no more context configurations than allowed")
  void staysWithinTheContextBudget() {
    final var census = ContextCensus.of(AbstractIT.class);

    assertThat(census.size())
        .as(ContextCensus.describe(census))
        .isPositive()
        .isLessThanOrEqualTo(MAX_CONTEXTS);
  }
}
