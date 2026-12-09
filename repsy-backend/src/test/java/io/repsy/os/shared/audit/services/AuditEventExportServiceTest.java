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
package io.repsy.os.shared.audit.services;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Audit log export cells (RPS-2848)")
class AuditEventExportServiceTest {

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"=1+1", "+cmd", "-2", "@SUM(A1)", "\tx"})
  @DisplayName("a cell a spreadsheet would read as a formula is prefixed with a quote")
  void formulaCellsArePrefixed(final String value) {
    assertThat(AuditEventExportService.csvCell(value)).startsWith("'").contains(value.strip());
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {"plain|plain", "a,b|\"a,b\"", "say \"hi\"|\"say \"\"hi\"\"\"", "=a,b|\"'=a,b\""})
  @DisplayName("a cell with a comma or a quote is quoted, its quotes doubled")
  void cellsAreQuotedPerRfc4180(final String value, final String expected) {
    assertThat(AuditEventExportService.csvCell(value)).isEqualTo(expected);
  }

  @Test
  @DisplayName("a line break is quoted, and an empty or missing cell is empty")
  void lineBreaksAndEmptyCells() {
    assertThat(AuditEventExportService.csvCell("a\nb")).isEqualTo("\"a\nb\"");
    assertThat(AuditEventExportService.csvCell(null)).isEmpty();
    assertThat(AuditEventExportService.csvCell("")).isEmpty();
  }

  @Test
  @DisplayName("a line joins its cells with commas and ends with CRLF")
  void lineEndsWithCrlf() {
    assertThat(AuditEventExportService.csvLine(Arrays.asList("a", null, "b,c")))
        .isEqualTo("a,,\"b,c\"\r\n");
  }
}
