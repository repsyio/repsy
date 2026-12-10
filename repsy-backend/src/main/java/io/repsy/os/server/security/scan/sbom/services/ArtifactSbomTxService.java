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
import io.repsy.os.generated.model.SbomItem;
import io.repsy.os.server.security.scan.repositories.VulnerabilityFindingRepository;
import io.repsy.os.server.security.scan.repositories.VulnerabilityScanRepository;
import io.repsy.os.server.security.scan.sbom.dtos.SbomComponent;
import io.repsy.os.server.security.scan.sbom.dtos.SbomComponentMatch;
import io.repsy.os.server.security.scan.sbom.dtos.SbomDocument;
import io.repsy.os.server.security.scan.sbom.dtos.SbomReplacement;
import io.repsy.os.server.security.scan.sbom.dtos.SbomSource;
import io.repsy.os.server.security.scan.sbom.dtos.SbomTarget;
import io.repsy.os.server.security.scan.sbom.dtos.StoredSbom;
import io.repsy.os.server.security.scan.sbom.entities.ArtifactSbom;
import io.repsy.os.server.security.scan.sbom.entities.ArtifactSbomComponent;
import io.repsy.os.server.security.scan.sbom.repositories.ArtifactSbomComponentRepository;
import io.repsy.os.server.security.scan.sbom.repositories.ArtifactSbomRepository;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The rows of the SBOMs of versions (RPS-2814). */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ArtifactSbomTxService {

  private final ArtifactSbomRepository sbomRepository;
  private final VulnerabilityScanRepository scanRepository;
  private final VulnerabilityFindingRepository findingRepository;
  private final ArtifactSbomComponentRepository componentRepository;

  /**
   * The most components of one SBOM kept for the component search (RPS-2818). The rest are not
   * indexed; {@code indexedComponentCount} of the SBOM says how many are.
   */
  public static final int MAX_INDEXED_COMPONENTS = 10_000;

  private static final int NAME_LENGTH = 512;
  private static final int VERSION_LENGTH = 255;
  private static final int PURL_LENGTH = 1024;
  private static final int TYPE_LENGTH = 64;

  /** The SBOMs kept for a version, by format, then source (RPS-2815). */
  public List<SbomItem> listSboms(
      final UUID repoId, final String artifactName, final String artifactVersion) {

    return this.sbomRepository
        .findAllByRepoIdAndArtifactNameAndArtifactVersionOrderByFormatAscSourceAsc(
            repoId, artifactName, artifactVersion)
        .stream()
        .map(ArtifactSbomTxService::toItem)
        .toList();
  }

  /**
   * The SBOM of a version in a format. Without a source it is the one the publisher shipped when
   * there is one, else the one the scanner made.
   *
   * @throws ItemNotFoundException {@code sbomNotFound} when the version has none
   */
  public StoredSbom getSbom(
      final UUID repoId,
      final String artifactName,
      final String artifactVersion,
      final String format,
      final @Nullable SbomSource source) {

    final var sources =
        source == null ? List.of(SbomSource.PUBLISHED, SbomSource.GENERATED) : List.of(source);

    for (final var candidate : sources) {
      final var sbom =
          this.sbomRepository.findByRepoIdAndArtifactNameAndArtifactVersionAndFormatAndSource(
              repoId, artifactName, artifactVersion, format, candidate);

      if (sbom.isPresent()) {
        return new StoredSbom(
            sbom.get().getFormat(), sbom.get().getStorageKey(), sbom.get().getScanId());
      }
    }

    throw new ItemNotFoundException(ProtocolErrorCodes.SBOM_NOT_FOUND);
  }

  /**
   * The components of every stored SBOM whose name or purl starts with {@code q}, ignoring case,
   * and, when a version is given, whose version is exactly that (RPS-2818). A blank {@code q}
   * matches every component. Sorted by name unless the page says otherwise, ties by id.
   */
  public Page<SbomComponentMatch> searchComponents(
      final @Nullable String q, final @Nullable String version, final Pageable pageable) {

    final var sort = pageable.getSort().isSorted() ? pageable.getSort() : Sort.by("name");
    final var page =
        PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort.and(Sort.by("id")));
    final var exact = trimmedOrNull(version);
    final var text = trimmedOrNull(q);

    if (text == null) {
      return exact == null
          ? this.componentRepository.findAllMatches(page)
          : this.componentRepository.findByVersion(exact, page);
    }

    return this.searchByPrefix(escapeLike(text.toLowerCase(Locale.ROOT)) + "%", exact, page);
  }

  private static @Nullable String trimmedOrNull(final @Nullable String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }

  private Page<SbomComponentMatch> searchByPrefix(
      final String prefix, final @Nullable String version, final Pageable page) {

    return version == null
        ? this.componentRepository.findByPrefix(prefix, page)
        : this.componentRepository.findByPrefixAndVersion(prefix, version, page);
  }

  private static String escapeLike(final String value) {
    return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }

  /** The findings of a scan per {@code packageName@packageVersion}. */
  public Map<String, Long> countFindingsByPackage(final UUID scanId) {
    final var counts = new HashMap<String, Long>();

    for (final var row : this.findingRepository.countByPackageAndScanId(scanId)) {
      counts.merge(
          packageKey(row.getPackageName(), row.getPackageVersion()), row.getCount(), Long::sum);
    }

    return counts;
  }

  /** The key {@link #countFindingsByPackage} answers a package version under. */
  public static String packageKey(final String packageName, final @Nullable String packageVersion) {
    return packageName + "@" + (packageVersion == null ? "" : packageVersion);
  }

  /**
   * Whether the repo of a scan keeps SBOMs (RPS-2837); false when the scan is gone (its version or
   * repo was deleted), which keeps nothing either.
   */
  public boolean isSbomEnabledForScan(final UUID scanId) {
    return this.scanRepository
        .findById(scanId)
        .map(scan -> scan.getRepo().isSbomEnabled())
        .orElse(false);
  }

  /**
   * The version a scan covered, or empty when the scan is gone (its version or repo was deleted).
   */
  public Optional<SbomTarget> findScanTarget(final UUID scanId) {
    return this.scanRepository
        .findById(scanId)
        .flatMap(
            scan -> {
              final var type = scan.getRepo().getType();

              return type == null
                  ? Optional.empty()
                  : Optional.of(
                      new SbomTarget(
                          scan.getRepo().getId(),
                          type.name(),
                          scan.getArtifactName(),
                          scan.getArtifactVersion()));
            });
  }

  /**
   * Records the SBOM the scanner made for a completed scan, in place of the GENERATED SBOM of the
   * version in the same format. The scans of the version are locked first, oldest first, as a
   * delete of the version locks them (VulnerabilityScanTxService#deleteScansForVersion), which
   * takes the SBOM rows in the same transaction: either the delete waits and then takes this row,
   * or this sees the scan gone and stores nothing.
   */
  @Transactional
  public SbomReplacement replaceGenerated(
      final UUID scanId,
      final SbomTarget target,
      final SbomInfo info,
      final String storageKey,
      final List<SbomComponent> components) {

    final var locked =
        this.scanRepository.lockAllByRepoIdAndArtifactNameAndArtifactVersion(
            target.repoId(), target.artifactName(), target.artifactVersion());

    if (!locked.contains(scanId.toString())) {
      return SbomReplacement.discarded();
    }

    final var existing =
        this.sbomRepository.findByRepoIdAndArtifactNameAndArtifactVersionAndFormatAndSource(
            target.repoId(),
            target.artifactName(),
            target.artifactVersion(),
            info.format(),
            SbomSource.GENERATED);
    final var sbom = existing.orElseGet(() -> newRow(target, info.format(), SbomSource.GENERATED));
    final var replaced = existing.map(ArtifactSbom::getStorageKey).orElse(null);

    sbom.setScanId(scanId);
    sbom.setSpecVersion(info.specVersion());
    sbom.setComponentCount(info.componentCount());
    sbom.setSizeBytes(info.sizeBytes());
    sbom.setSha256(info.sha256());
    sbom.setStorageKey(storageKey);

    // On every save, so a replaced SBOM takes the time of the new one. createdAt is a plain
    // column: with @CreationTimestamp Hibernate dropped the update with HHH000502 (RPS-2878).
    sbom.setCreatedAt(Instant.now());

    this.saveWithComponents(sbom, components);

    return SbomReplacement.stored(replaced);
  }

  private static SbomItem toItem(final ArtifactSbom sbom) {
    return new SbomItem()
        .format(sbom.getFormat())
        .specVersion(sbom.getSpecVersion())
        .source(io.repsy.os.generated.model.SbomSource.valueOf(sbom.getSource().name()))
        .componentCount(sbom.getComponentCount())
        .indexedComponentCount(sbom.getIndexedComponentCount())
        .sizeBytes(sbom.getSizeBytes())
        .sha256(sbom.getSha256())
        .createdAt(sbom.getCreatedAt())
        .scanId(sbom.getScanId());
  }

  /**
   * Records an SBOM the publisher shipped with the version (RPS-2816), in place of the version's
   * earlier PUBLISHED SBOM of the same format.
   *
   * @return the storage key of the SBOM it replaced, if there was one
   */
  @Transactional
  public @Nullable String replacePublished(
      final SbomTarget target,
      final SbomDocument document,
      final long sizeBytes,
      final String sha256,
      final String storageKey,
      final List<SbomComponent> components) {

    final var existing =
        this.sbomRepository.findByRepoIdAndArtifactNameAndArtifactVersionAndFormatAndSource(
            target.repoId(),
            target.artifactName(),
            target.artifactVersion(),
            document.format(),
            SbomSource.PUBLISHED);
    final var sbom =
        existing.orElseGet(() -> newRow(target, document.format(), SbomSource.PUBLISHED));
    final var replaced = existing.map(ArtifactSbom::getStorageKey).orElse(null);

    sbom.setSpecVersion(document.specVersion());
    sbom.setComponentCount(document.componentCount());
    sbom.setSizeBytes(sizeBytes);
    sbom.setSha256(sha256);
    sbom.setStorageKey(storageKey);

    // On every save, so a replaced SBOM takes the time of the new one. createdAt is a plain
    // column: with @CreationTimestamp Hibernate dropped the update with HHH000502 (RPS-2878).
    sbom.setCreatedAt(Instant.now());

    this.saveWithComponents(sbom, components);

    return replaced;
  }

  /**
   * Saves an SBOM row and puts its components in place of the ones it had, up to {@link
   * #MAX_INDEXED_COMPONENTS}; a component the document lists twice is kept once.
   */
  private void saveWithComponents(final ArtifactSbom sbom, final List<SbomComponent> components) {
    final var rows = new LinkedHashMap<List<@Nullable String>, ArtifactSbomComponent>();

    for (final var component : components) {
      if (rows.size() == MAX_INDEXED_COMPONENTS) {
        break;
      }

      final var row = toRow(component);
      rows.putIfAbsent(Arrays.asList(row.getName(), row.getVersion(), row.getPurl()), row);
    }

    sbom.setIndexedComponentCount(rows.size());

    final var saved = this.sbomRepository.saveAndFlush(sbom);

    this.componentRepository.deleteBySbomId(saved.getId());

    for (final var row : rows.values()) {
      row.setSbomId(saved.getId());
    }

    this.componentRepository.saveAll(rows.values());
  }

  private static ArtifactSbomComponent toRow(final SbomComponent component) {
    final var row = new ArtifactSbomComponent();
    final var name = cut(component.name(), NAME_LENGTH);
    final var purl = cutNullable(component.purl(), PURL_LENGTH);

    row.setName(name);
    row.setNameKey(name.toLowerCase(Locale.ROOT));
    row.setVersion(cutNullable(component.version(), VERSION_LENGTH));
    row.setPurl(purl);
    row.setPurlKey(purl == null ? null : purl.toLowerCase(Locale.ROOT));
    row.setType(cutNullable(component.type(), TYPE_LENGTH));
    return row;
  }

  private static String cut(final String value, final int length) {
    return value.length() <= length ? value : value.substring(0, length);
  }

  private static @Nullable String cutNullable(final @Nullable String value, final int length) {
    return value == null ? null : cut(value, length);
  }

  private static ArtifactSbom newRow(
      final SbomTarget target, final String format, final SbomSource source) {
    final var sbom = new ArtifactSbom();
    sbom.setRepoId(target.repoId());
    sbom.setArtifactName(target.artifactName());
    sbom.setArtifactVersion(target.artifactVersion());
    sbom.setFormat(format);
    sbom.setSource(source);
    return sbom;
  }
}
