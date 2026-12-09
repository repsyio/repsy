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
package io.repsy.os.shared.audit.dtos;

import java.util.Locale;

/** The file format of an audit log export (RPS-2848), by its {@code format} query value. */
public enum AuditExportFormat {
  CSV("csv", "text/csv"),
  JSON("json", "application/json");

  private final String value;
  private final String mediaType;

  AuditExportFormat(final String value, final String mediaType) {
    this.value = value;
    this.mediaType = mediaType;
  }

  public String getValue() {
    return this.value;
  }

  public String getMediaType() {
    return this.mediaType;
  }

  /** The format of a query value, case-insensitive. */
  public static AuditExportFormat fromValue(final String value) {
    final var wanted = value.strip().toLowerCase(Locale.ROOT);

    for (final var format : values()) {
      if (format.value.equals(wanted)) {
        return format;
      }
    }

    throw new IllegalArgumentException("Unknown export format " + value);
  }
}
