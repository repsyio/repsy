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
package io.repsy.os.server.security.scan.sbom.services;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.scanner.dtos.SbomInfo;
import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.services.StorageStrategy;
import io.repsy.os.generated.model.SbomComponentItem;
import io.repsy.os.server.security.scan.sbom.dtos.SbomComponent;
import io.repsy.os.server.security.scan.sbom.dtos.SbomDocument;
import io.repsy.os.server.security.scan.sbom.dtos.SbomTarget;
import io.repsy.os.server.security.scan.sbom.dtos.StoredSbom;
import io.repsy.os.server.security.scan.sbom.utils.CycloneDxUtils;
import io.repsy.os.server.security.scan.sbom.utils.SbomDocumentUtils;
import io.repsy.os.server.security.scan.sbom.utils.SpdxUtils;
import io.repsy.os.shared.usage.dtos.UsageChangedInfo;
import io.repsy.os.shared.usage.services.UsageUpdateService;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The SBOM files of versions (RPS-2814). A document is kept gzipped in the storage of the repo's
 * type, under {@code sbom/<repoId>/}, beside the repo directories (whose names are UUIDs) and not
 * in them, so no listing of a repo shows it. Its bytes count toward the repo's disk usage.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ArtifactSbomService {

  static final String SBOM_DIRECTORY = "sbom";
  private static final String GZIP_SUFFIX = ".gz";

  /** The largest SBOM a publisher may ship that is kept (RPS-2816); a larger one is ignored. */
  public static final long MAX_PUBLISHED_BYTES = 32L * 1024 * 1024;

  /** The properties the components of an SBOM sort by. */
  public static final Set<String> COMPONENT_SORT_PROPERTIES =
      Set.of("name", "version", "type", "findingCount");

  private static final Sort DEFAULT_COMPONENT_SORT = Sort.by("name");

  private final ArtifactSbomTxService sbomTxService;
  private final UsageUpdateService usageUpdateService;
  private final ObjectMapper objectMapper;

  @Qualifier("storageStrategiesByRepoType")
  private final Map<String, StorageStrategy> storageStrategiesByRepoType;

  /** Reads a document and answers it gzipped. */
  public static byte[] gzip(final InputStream document) throws IOException {
    final var out = new ByteArrayOutputStream();

    try (var gzip = new GZIPOutputStream(out)) {
      document.transferTo(gzip);
    }

    return out.toByteArray();
  }

  /** Whether the SBOM a scan made is kept: its repo has SBOMs on (RPS-2837). */
  public boolean keepsGeneratedSbom(final UUID scanId) {
    return this.sbomTxService.isSbomEnabledForScan(scanId);
  }

  /**
   * Stores the SBOM the scanner made for a completed scan and records it in place of the version's
   * earlier one, whose file is then taken away. Nothing is kept when the scan is gone by then.
   */
  public void storeGenerated(final UUID scanId, final SbomInfo info, final byte[] gzipped) {
    final var target = this.sbomTxService.findScanTarget(scanId).orElse(null);

    if (target == null) {
      log.debug("Not storing the SBOM of scan {}: the scan is gone", scanId);
      return;
    }

    final var storageKey = storageKey(target.repoId(), UUID.randomUUID(), info.format());
    final var components = this.readGzipped(info.format(), gzipped, scanId);
    this.write(target, storageKey, gzipped);

    try {
      final var replacement =
          this.sbomTxService.replaceGenerated(scanId, target, info, storageKey, components);
      final var replaced = replacement.replacedStorageKey();

      if (!replacement.stored()) {
        this.delete(target.repoType(), target.repoId(), storageKey);
      } else if (replaced != null) {
        this.delete(target.repoType(), target.repoId(), replaced);
      }
    } catch (final RuntimeException exception) {
      this.delete(target.repoType(), target.repoId(), storageKey);
      throw exception;
    }
  }

  /**
   * Keeps an SBOM the publisher shipped with a version (RPS-2816), in place of its earlier one of
   * the same format. The bytes may be the document or an in-toto statement or DSSE envelope around
   * it. Anything that is not CycloneDX or SPDX JSON, or is larger than {@link
   * #MAX_PUBLISHED_BYTES}, is ignored with a log line; this never fails.
   *
   * @return whether it was kept
   */
  public boolean storePublished(final SbomTarget target, final byte[] bytes, final String origin) {
    if (bytes.length > MAX_PUBLISHED_BYTES) {
      log.info("Ignoring the published SBOM {} of {}: it is too large", origin, describe(target));
      return false;
    }

    final JsonNode document;

    try {
      document = SbomDocumentUtils.unwrap(this.objectMapper.readTree(bytes), this.objectMapper);
    } catch (final JacksonException _) {
      log.info("Ignoring the published SBOM {} of {}: it is not JSON", origin, describe(target));
      return false;
    }

    final var described = SbomDocumentUtils.describe(document).orElse(null);

    if (described == null) {
      log.info(
          "Ignoring the published SBOM {} of {}: it is neither CycloneDX nor SPDX",
          origin,
          describe(target));
      return false;
    }

    try {
      this.keepPublished(
          target,
          described,
          this.objectMapper.writeValueAsBytes(document),
          componentsOf(described.format(), document));
      return true;
    } catch (final IOException | RuntimeException exception) {
      log.warn("Failed to keep the published SBOM {} of {}", origin, describe(target), exception);
      return false;
    }
  }

  private void keepPublished(
      final SbomTarget target,
      final SbomDocument described,
      final byte[] document,
      final List<SbomComponent> components)
      throws IOException {

    final var storageKey = storageKey(target.repoId(), UUID.randomUUID(), described.format());
    this.write(target, storageKey, gzip(new ByteArrayInputStream(document)));

    try {
      final var replaced =
          this.sbomTxService.replacePublished(
              target, described, document.length, sha256(document), storageKey, components);

      if (replaced != null) {
        this.delete(target.repoType(), target.repoId(), replaced);
      }
    } catch (final RuntimeException exception) {
      this.delete(target.repoType(), target.repoId(), storageKey);
      throw exception;
    }
  }

  private static String describe(final SbomTarget target) {
    return target.artifactName() + "@" + target.artifactVersion();
  }

  private static String sha256(final byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (final NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is not available", exception);
    }
  }

  /**
   * Opens a stored SBOM document, unzipped. The caller closes it.
   *
   * @throws ItemNotFoundException {@code sbomNotFound} when its file is gone
   */
  public InputStream openDocument(
      final String repoType, final UUID repoId, final String storageKey) {
    try {
      final var resource =
          this.strategy(repoType)
              .get(StoragePath.ofPath(storageKey), repoId.toString())
              .orElseThrow(() -> new ItemNotFoundException(ProtocolErrorCodes.SBOM_NOT_FOUND));

      return new GZIPInputStream(resource.getInputStream());
    } catch (final IOException exception) {
      throw new UncheckedIOException("Failed to read the SBOM file " + storageKey, exception);
    }
  }

  /**
   * One page of the components of a stored SBOM, filtered by {@code q} (name or purl contains) and
   * {@code license}, each with the findings the scan that made it has in it (RPS-2815). The
   * document is read whole: the scanner refuses an SBOM above its size limit.
   */
  public Page<SbomComponentItem> listComponents(
      final String repoType,
      final UUID repoId,
      final StoredSbom sbom,
      final @Nullable String q,
      final @Nullable String license,
      final Pageable pageable) {

    final var components = this.readComponents(repoType, repoId, sbom);
    final var scanId = sbom.scanId();
    final Map<String, Long> findings =
        scanId == null ? Map.of() : this.sbomTxService.countFindingsByPackage(scanId);
    final var needle = q == null || q.isBlank() ? null : q.toLowerCase(Locale.ROOT);
    final var items =
        components.stream()
            .filter(component -> matches(component, needle, license))
            .map(component -> toItem(component, findings))
            .sorted(
                comparator(
                    pageable.getSort().isSorted() ? pageable.getSort() : DEFAULT_COMPONENT_SORT))
            .toList();

    final var from = (int) Math.min(pageable.getOffset(), items.size());
    final var to = Math.min(from + pageable.getPageSize(), items.size());

    return new PageImpl<>(items.subList(from, to), pageable, items.size());
  }

  private List<SbomComponent> readComponents(
      final String repoType, final UUID repoId, final StoredSbom sbom) {

    try (var document = this.openDocument(repoType, repoId, sbom.storageKey())) {
      return componentsOf(sbom.format(), this.objectMapper.readTree(document));
    } catch (final IOException | JacksonException exception) {
      throw new IllegalStateException(
          "Failed to read the SBOM file " + sbom.storageKey(), exception);
    }
  }

  /**
   * The components of an SBOM the scanner made, for the component search. A document that cannot be
   * read is still kept; it is only not searchable.
   */
  private List<SbomComponent> readGzipped(
      final String format, final byte[] gzipped, final UUID scanId) {

    try (var document = new GZIPInputStream(new ByteArrayInputStream(gzipped))) {
      return componentsOf(format, this.objectMapper.readTree(document));
    } catch (final IOException | JacksonException exception) {
      log.warn("Failed to read the components of the SBOM of scan {}", scanId, exception);
      return List.of();
    }
  }

  private static List<SbomComponent> componentsOf(final String format, final JsonNode document) {
    return SbomDocumentUtils.SPDX.equals(format)
        ? SpdxUtils.readComponents(document)
        : CycloneDxUtils.readComponents(document);
  }

  private static boolean matches(
      final SbomComponent component,
      final @Nullable String needle,
      final @Nullable String license) {

    return matchesText(component, needle) && hasLicense(component, license);
  }

  private static boolean matchesText(final SbomComponent component, final @Nullable String needle) {
    if (needle == null) {
      return true;
    }

    final var purl = component.purl();

    return component.name().toLowerCase(Locale.ROOT).contains(needle)
        || (purl != null && purl.toLowerCase(Locale.ROOT).contains(needle));
  }

  private static boolean hasLicense(final SbomComponent component, final @Nullable String license) {
    if (license == null || license.isBlank()) {
      return true;
    }

    final var wanted = license.trim();

    return component.licenses().stream().anyMatch(l -> l.equalsIgnoreCase(wanted));
  }

  private static SbomComponentItem toItem(
      final SbomComponent component, final Map<String, Long> findings) {

    // A finding names the package one way; the names are alternatives, so the largest count wins.
    final var findingCount =
        component.packageNames().stream()
            .mapToLong(
                name ->
                    findings.getOrDefault(
                        ArtifactSbomTxService.packageKey(name, component.version()), 0L))
            .max()
            .orElse(0L);

    return new SbomComponentItem()
        .name(component.name())
        .version(component.version())
        .purl(component.purl())
        .type(component.type())
        .licenses(component.licenses())
        .findingCount((int) findingCount);
  }

  private static Comparator<SbomComponentItem> comparator(final Sort sort) {
    Comparator<SbomComponentItem> comparator = null;

    for (final var order : sort) {
      var next = comparatorOf(order.getProperty());

      if (order.isDescending()) {
        next = next.reversed();
      }

      comparator = comparator == null ? next : comparator.thenComparing(next);
    }

    final Comparator<SbomComponentItem> tieBreak =
        Comparator.comparing(SbomComponentItem::getName, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(text(SbomComponentItem::getPurl));

    return comparator == null ? tieBreak : comparator.thenComparing(tieBreak);
  }

  private static Comparator<SbomComponentItem> comparatorOf(final String property) {
    return switch (property) {
      case "version" -> text(SbomComponentItem::getVersion);
      case "type" -> text(SbomComponentItem::getType);
      case "findingCount" -> Comparator.comparing(SbomComponentItem::getFindingCount);
      default -> text(SbomComponentItem::getName);
    };
  }

  private static Comparator<SbomComponentItem> text(
      final Function<SbomComponentItem, @Nullable String> field) {
    return Comparator.comparing(field, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER));
  }

  /** Takes away the files of SBOM rows that were deleted with their version. */
  public void deleteFiles(
      final String repoType, final UUID repoId, final Collection<String> storageKeys) {
    for (final var storageKey : storageKeys) {
      this.delete(repoType, repoId, storageKey);
    }
  }

  /**
   * Takes away every SBOM file of a repo that is being deleted. The usage is not updated: it lives
   * on the repo row, which goes with the repo.
   */
  public void deleteRepo(final String repoType, final UUID repoId) {
    this.strategy(repoType).delete(StoragePath.ofPath(SBOM_DIRECTORY + "/" + repoId));
  }

  static String storageKey(final UUID repoId, final UUID fileId, final String format) {
    return SBOM_DIRECTORY
        + "/"
        + repoId
        + "/"
        + fileId
        + SbomDocumentUtils.fileSuffix(format)
        + GZIP_SUFFIX;
  }

  private void write(final SbomTarget target, final String storageKey, final byte[] gzipped) {
    final var usages =
        this.strategy(target.repoType())
            .write(
                target.repoId().toString(),
                StoragePath.ofPath(storageKey),
                new ByteArrayInputStream(gzipped));

    this.usageUpdateService.updateUsage(new UsageChangedInfo(target.repoId(), usages));
  }

  // Never throws: a file that cannot be taken away is logged, and the row is gone either way.
  private void delete(final String repoType, final UUID repoId, final String storageKey) {
    try {
      final var strategy = this.strategy(repoType);
      final var path = StoragePath.ofPath(storageKey);
      final var size = strategy.calculatePathUsage(path);
      strategy.delete(path);
      this.usageUpdateService.updateUsage(new UsageChangedInfo(repoId, BaseUsages.ofDisk(-size)));
    } catch (final RuntimeException exception) {
      log.warn("Failed to delete the SBOM file {}", storageKey, exception);
    }
  }

  private StorageStrategy strategy(final String repoType) {
    final var strategy = this.storageStrategiesByRepoType.get(repoType);

    if (strategy == null) {
      throw new IllegalStateException("No storage for repo type " + repoType);
    }

    return strategy;
  }
}
