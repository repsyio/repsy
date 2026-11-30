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

import java.util.Arrays;
import org.springframework.boot.test.context.SpringBootTestContextBootstrapper;
import org.springframework.test.context.MergedContextConfiguration;

/**
 * Lists each configuration class of a {@code @SpringBootTest} context once (RPS-2780).
 *
 * <p>Spring Boot adds the classes of an inherited {@code @SpringBootTest} once per level it reads
 * them from, and a {@code @Nested} group reads one level more than the class around it. The list is
 * part of the context cache key, so the group booted a second context that differed from the first
 * in nothing else. Put {@code @BootstrapWith(DistinctClassesBootstrapper.class)} on the base class.
 */
public class DistinctClassesBootstrapper extends SpringBootTestContextBootstrapper {

  @Override
  protected Class<?>[] getOrFindConfigurationClasses(
      final MergedContextConfiguration configuration) {

    return Arrays.stream(super.getOrFindConfigurationClasses(configuration))
        .distinct()
        .toArray(Class<?>[]::new);
  }
}
