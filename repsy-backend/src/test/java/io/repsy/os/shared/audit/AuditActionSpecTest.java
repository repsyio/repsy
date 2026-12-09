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
package io.repsy.os.shared.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.os.generated.model.AuditAction;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.dtos.AuditExportFormat;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Audit action codes in the spec (RPS-2848)")
class AuditActionSpecTest {

  @Test
  @DisplayName("every recorded action code is a value of the spec's AuditAction enum")
  void everyActionIsInTheSpec() {
    final var codes =
        Arrays.stream(AuditActions.class.getDeclaredFields())
            .filter(field -> Modifier.isStatic(field.getModifiers()))
            .filter(field -> field.getType() == String.class)
            .map(AuditActionSpecTest::valueOf)
            .toList();

    assertThat(codes).isNotEmpty();
    assertThat(codes).allSatisfy(code -> assertThat(AuditAction.fromValue(code)).isNotNull());
  }

  @Test
  @DisplayName("an export format is read by its value, case-insensitive, and an unknown one fails")
  void exportFormatIsReadByValue() {
    assertThat(AuditExportFormat.fromValue("CSV")).isEqualTo(AuditExportFormat.CSV);
    assertThat(AuditExportFormat.fromValue(" json ")).isEqualTo(AuditExportFormat.JSON);
    assertThatThrownBy(() -> AuditExportFormat.fromValue("xml"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static String valueOf(final java.lang.reflect.Field field) {
    try {
      return (String) field.get(null);
    } catch (final IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }
}
