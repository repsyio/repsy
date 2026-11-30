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
package io.repsy.libs.testsupport;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.BootstrapWith;
import org.springframework.test.context.TestPropertySource;

@DisplayName("ContextCensus: the distinct Spring contexts of the integration test classes")
class ContextCensusTest {

  @Test
  @DisplayName("classes with the same annotations share one entry, with their @Nested groups")
  void sharesOneEntryBetweenClassesOfTheSameConfiguration() {
    final var census = ContextCensus.of(Base.class);

    assertThat(census.values())
        .containsExactlyInAnyOrder(
            List.of(
                Plain.class.getName(), WithGroup.class.getName(), WithGroup.Group.class.getName()),
            List.of(OtherProperties.class.getName()));
  }

  @Test
  @DisplayName("the description starts with the count and names the classes")
  void describesTheEntries() {
    assertThat(ContextCensus.describe(ContextCensus.of(Base.class)))
        .startsWith("2 Spring context configurations\n")
        .contains(WithGroup.Group.class.getName());
  }

  @Configuration(proxyBeanMethods = false)
  static class EmptyConfiguration {}

  @BootstrapWith(DistinctClassesBootstrapper.class)
  @SpringBootTest(classes = EmptyConfiguration.class)
  abstract static class Base {}

  static class Plain extends Base {}

  static class WithGroup extends Base {
    @Nested
    class Group {}
  }

  @TestPropertySource(properties = "census.fixture=true")
  static class OtherProperties extends Base {}
}
