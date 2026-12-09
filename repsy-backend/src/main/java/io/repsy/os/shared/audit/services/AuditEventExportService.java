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

import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.os.generated.model.AuditEventItem;
import io.repsy.os.shared.audit.dtos.AuditEventFilter;
import io.repsy.os.shared.audit.dtos.AuditExportFormat;
import io.repsy.os.shared.audit.mappers.AuditEventMapper;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Writes the audit log as CSV or JSON (RPS-2848). The export reads the events in pages, so it holds
 * one page in memory, and it ends at the instant it was asked for, so events recorded while it
 * streams neither appear nor shift the pages.
 */
@Service
@RequiredArgsConstructor
public class AuditEventExportService {

  /** The most events one export holds; more is answered with 400 {@code exportTooLarge}. */
  public static final int MAX_EVENTS = 100_000;

  static final int PAGE_SIZE = 1_000;

  /** The header row of a CSV export, the fields of {@code AuditEventItem} in order. */
  public static final List<String> CSV_HEADER =
      List.of(
          "id",
          "createdAt",
          "actorType",
          "actorName",
          "credentialName",
          "channel",
          "sourceIp",
          "userAgent",
          "action",
          "targetType",
          "targetName",
          "repoName",
          "outcome",
          "details");

  private static final String CRLF = "\r\n";

  private final AuditEventQueryService queryService;
  private final AuditEventMapper mapper;
  private final ObjectMapper objectMapper;

  /**
   * Checks the size of the export and returns its filter, ended at now. Throws 400 {@code
   * exportTooLarge} when more than {@link #MAX_EVENTS} events match.
   */
  public AuditEventFilter prepare(final AuditEventFilter filter) {
    final var bounded = filter.endingBy(Instant.now());

    if (this.queryService.countEvents(bounded) > MAX_EVENTS) {
      throw new BadRequestException(ProtocolErrorCodes.EXPORT_TOO_LARGE);
    }

    return bounded;
  }

  /** Writes the events of a filter that {@link #prepare} returned, newest first. */
  public void write(
      final AuditEventFilter filter, final AuditExportFormat format, final OutputStream out)
      throws IOException {

    if (format == AuditExportFormat.CSV) {
      this.writeCsv(filter, out);
    } else {
      this.writeJson(filter, out);
    }

    out.flush();
  }

  private void writeCsv(final AuditEventFilter filter, final OutputStream out) throws IOException {
    write(out, csvLine(CSV_HEADER));

    this.forEachItem(filter, item -> write(out, csvLine(this.csvCells(item))));
  }

  private void writeJson(final AuditEventFilter filter, final OutputStream out) throws IOException {
    final var first = new boolean[] {true};

    write(out, "[");
    this.forEachItem(
        filter,
        item -> {
          if (!first[0]) {
            write(out, ",");
          }
          first[0] = false;
          writeBytes(out, this.objectMapper.writeValueAsBytes(item));
        });
    write(out, "]");
  }

  private void forEachItem(final AuditEventFilter filter, final ItemWriter writer) {
    var page = 0;
    var more = true;

    while (more) {
      final var events =
          this.queryService.findEvents(
              filter, PageRequest.of(page, PAGE_SIZE, AuditEventQueryService.newestFirst()));

      events.forEach(event -> writer.write(this.mapper.toItem(event)));
      more = events.hasNext();
      page++;
    }
  }

  private List<@Nullable String> csvCells(final AuditEventItem item) {
    // Arrays.asList, not List.of: the optional fields are null.
    return Arrays.asList(
        Objects.toString(item.getId()),
        Objects.toString(item.getCreatedAt()),
        item.getActorType().name(),
        item.getActorName(),
        item.getCredentialName(),
        item.getChannel().name(),
        item.getSourceIp(),
        item.getUserAgent(),
        item.getAction().getValue(),
        item.getTargetType(),
        item.getTargetName(),
        item.getRepoName(),
        item.getOutcome().name(),
        this.objectMapper.writeValueAsString(item.getDetails()));
  }

  static String csvLine(final List<? extends @Nullable String> cells) {
    final var line = new StringBuilder();

    for (var i = 0; i < cells.size(); i++) {
      if (i > 0) {
        line.append(',');
      }
      line.append(csvCell(cells.get(i)));
    }

    return line.append(CRLF).toString();
  }

  /**
   * One RFC 4180 cell. A cell a spreadsheet would read as a formula (it starts with {@code =},
   * {@code +}, {@code -}, {@code @}, a tab or a carriage return) is prefixed with {@code '}; a cell
   * with a comma, a quote or a line break is quoted, its quotes doubled.
   */
  static String csvCell(final @Nullable String value) {
    if (value == null || value.isEmpty()) {
      return "";
    }

    final var safe = isFormula(value.charAt(0)) ? "'" + value : value;

    return needsQuotes(safe) ? '"' + safe.replace("\"", "\"\"") + '"' : safe;
  }

  private static boolean needsQuotes(final String cell) {
    return cell.chars().anyMatch(c -> ",\"\r\n".indexOf(c) >= 0);
  }

  private static boolean isFormula(final char first) {
    return "=+-@\t\r".indexOf(first) >= 0;
  }

  private static void write(final OutputStream out, final String text) {
    writeBytes(out, text.getBytes(StandardCharsets.UTF_8));
  }

  private static void writeBytes(final OutputStream out, final byte[] bytes) {
    try {
      out.write(bytes);
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @FunctionalInterface
  private interface ItemWriter {
    void write(AuditEventItem item);
  }
}
