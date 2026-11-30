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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.test.context.BootstrapUtils;
import org.springframework.test.context.MergedContextConfiguration;
import org.springframework.util.ClassUtils;

/**
 * The distinct Spring context configurations of every integration test class on the classpath that
 * extends a base class (RPS-1353, RPS-2780).
 *
 * <p>Every context of a test JVM keeps its own connection pool to the one PostgreSQL container that
 * the classes of that JVM share, and Spring's own context cache holds 32 contexts at most, so a run
 * with more distinct configurations also boots contexts again after the cache evicted them. A class
 * that adds one more context with a {@code @MockitoBean}, a {@code @DynamicPropertySource} of its
 * own or an {@code @Import} pays for it in every full run, so each product caps their number.
 *
 * <p>The census reads annotations only and boots no context. It does not depend on which classes a
 * run executes, in which order, or in how many JVMs, so a change that goes over the cap fails the
 * same way everywhere.
 */
public final class ContextCensus {

  private ContextCensus() {}

  /**
   * Returns each distinct context configuration with the names of the classes that use it, in the
   * order of the first class name. The classes are the concrete subclasses of {@code baseClass} in
   * its package and below, with their {@code @Nested} classes.
   */
  public static Map<MergedContextConfiguration, List<String>> of(final Class<?> baseClass) {
    final var scanner = new ClassPathScanningCandidateComponentProvider(false);
    scanner.addIncludeFilter(new AssignableTypeFilter(baseClass));

    final var classNames = new TreeSet<String>();
    scanner
        .findCandidateComponents(baseClass.getPackageName())
        .forEach(candidate -> classNames.add(candidate.getBeanClassName()));

    return classNames.stream()
        .map(name -> ClassUtils.resolveClassName(name, baseClass.getClassLoader()))
        .flatMap(ContextCensus::withNestedClasses)
        .collect(
            Collectors.groupingBy(
                ContextCensus::configurationOf,
                LinkedHashMap::new,
                Collectors.mapping(Class::getName, Collectors.toList())));
  }

  /** One line per configuration, for the failure message of a product's cap. */
  public static String describe(final Map<MergedContextConfiguration, List<String>> census) {
    return census.values().stream()
        .map(classes -> "%d class(es): %s".formatted(classes.size(), String.join(", ", classes)))
        .collect(Collectors.joining("\n", census.size() + " Spring context configurations\n", ""));
  }

  private static Stream<Class<?>> withNestedClasses(final Class<?> testClass) {
    return Stream.concat(
        Stream.of(testClass),
        Arrays.stream(testClass.getDeclaredClasses())
            .filter(nested -> nested.isAnnotationPresent(Nested.class))
            .flatMap(ContextCensus::withNestedClasses));
  }

  private static MergedContextConfiguration configurationOf(final Class<?> testClass) {
    return BootstrapUtils.resolveTestContextBootstrapper(testClass)
        .buildMergedContextConfiguration();
  }
}
