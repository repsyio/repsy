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
package io.repsy.os.server.security.scan.sbom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.repsy.core.events.ArtifactVersionDeletedEvent;
import io.repsy.os.AbstractIT;
import io.repsy.os.server.security.scan.sbom.dtos.SbomSource;
import io.repsy.os.server.security.scan.sbom.entities.ArtifactSbom;
import io.repsy.os.server.security.scan.sbom.repositories.ArtifactSbomRepository;
import io.repsy.os.server.security.scan.dtos.ScanStatus;
import io.repsy.os.server.security.scan.entities.VulnerabilityScan;
import io.repsy.os.server.security.scan.repositories.VulnerabilityScanRepository;
import io.repsy.os.server.security.scan.services.VulnerabilityScanVersionRenameService;
import io.repsy.os.server.security.shared.schedulers.TrivyScanStatusPoller;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The SBOM of a scanned version (RPS-2814): the poller stores what the scanner made for a completed
 * scan, a newer scan replaces it, and it goes with the version and with the repo. A stand-in
 * scanner answers for the scans of this class only; any other scan id gets a 503, which the poller
 * leaves for the next tick, so the scans of other classes in the shared database are not touched.
 */
@DisplayName("SBOM of a scanned version: stored, replaced, renamed and removed (RPS-2814)")
class ArtifactSbomLifecycleIT extends AbstractIT {

  private static final String ARTIFACT = "lib";
  private static final String VERSION = "1.0.0";
  private static final String API_KEY = "it-sbom-key";

  /** The CycloneDX document of each scan the stand-in knows, by scan id. */
  private static final Map<String, String> DOCUMENTS = new ConcurrentHashMap<>();

  private static final HttpServer SCANNER = startScanner();

  @Autowired private TrivyScanStatusPoller poller;
  @Autowired private ArtifactSbomRepository sbomRepository;
  @Autowired private VulnerabilityScanRepository scanRepository;
  @Autowired private VulnerabilityScanVersionRenameService renameService;
  @Autowired private ApplicationEventPublisher events;

  @DynamicPropertySource
  static void registerScanner(final DynamicPropertyRegistry registry) {
    registry.add("repsy.security.scanner", () -> "enabled");
    registry.add(
        "repsy.security.trivy.scanner-base-url",
        () -> "http://127.0.0.1:" + SCANNER.getAddress().getPort());
    registry.add("repsy.security.trivy.api-key", () -> API_KEY);
    // The test polls itself.
    registry.add("repsy.security.trivy.poll-interval-ms", () -> "86400000");
  }

  @AfterAll
  static void stopScanner() {
    SCANNER.stop(0);
  }

  private static HttpServer startScanner() {
    try {
      final var server =
          HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      server.createContext("/scan/", ArtifactSbomLifecycleIT::answer);
      server.setExecutor(Executors.newCachedThreadPool());
      server.start();
      return server;
    } catch (final IOException exception) {
      throw new UncheckedIOException(exception);
    }
  }

  private static void answer(final HttpExchange exchange) throws IOException {
    final var path = exchange.getRequestURI().getPath().substring("/scan/".length());
    final var sbomRequest = path.endsWith("/sbom");
    final var scanId = sbomRequest ? path.substring(0, path.indexOf('/')) : path;
    final var document = DOCUMENTS.get(scanId);

    if (document == null) {
      reply(exchange, 503, "{\"message\":\"busy\"}");
    } else if (sbomRequest) {
      reply(exchange, 200, document);
    } else {
      reply(exchange, 200, completed(scanId, document));
    }
  }

  private static String completed(final String scanId, final String document) {
    final var sbom =
        document.isEmpty()
            ? "\"sbom\":null,\"sbomError\":\"sbomFailed\""
            : "\"sbom\":{\"format\":\"cyclonedx\",\"specVersion\":\"1.6\",\"componentCount\":1,"
                + "\"sizeBytes\":"
                + document.getBytes(StandardCharsets.UTF_8).length
                + ",\"sha256\":\"abc\"},\"sbomError\":null";
    return "{\"scanId\":\""
        + scanId
        + "\",\"status\":\"COMPLETED\",\"result\":{\"findings\":[],\"scannerVersion\":\"0.66.0\"},"
        + "\"errorMessage\":null,"
        + sbom
        + "}";
  }

  private static void reply(final HttpExchange exchange, final int status, final String body)
      throws IOException {
    final var bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }

  private static String document(final String name) {
    return "{\"bomFormat\":\"CycloneDX\",\"specVersion\":\"1.6\",\"components\":[{\"name\":\""
        + name
        + "\"}]}";
  }

  /** A scan the scanner has completed with {@code document} as its SBOM ("" for none). */
  private VulnerabilityScan completedScan(final Repo repo, final String document) {
    final var scan = new VulnerabilityScan();
    scan.setRepo(repo);
    scan.setArtifactName(ARTIFACT);
    scan.setArtifactVersion(VERSION);
    scan.setStatus(ScanStatus.PENDING);
    final var saved = this.scanRepository.saveAndFlush(scan);
    DOCUMENTS.put(saved.getId().toString(), document);
    return saved;
  }

  private Optional<ArtifactSbom> sbomOf(final Repo repo, final String version) {
    this.entityManager.flush();
    this.entityManager.clear();
    return this.sbomRepository.findByRepoIdAndArtifactNameAndArtifactVersionAndFormatAndSource(
        repo.getId(), ARTIFACT, version, "cyclonedx", SbomSource.GENERATED);
  }

  private static Path fileOf(final Repo repo, final ArtifactSbom sbom) {
    return STORAGE_ROOT.resolve(protocolDir(repo.getType())).resolve(sbom.getStorageKey());
  }

  private static String gunzip(final Path file) throws IOException {
    try (var in = new GZIPInputStream(Files.newInputStream(file))) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private ArtifactSbom scannedSbom(final Repo repo, final String document) {
    final var scan = this.completedScan(repo, document);
    this.poller.pollActiveScans();
    final var sbom = this.sbomOf(repo, VERSION).orElseThrow();
    assertThat(sbom.getScanId()).isEqualTo(scan.getId());
    return sbom;
  }

  @ParameterizedTest
  @EnumSource(
      value = RepoType.class,
      names = {"MAVEN", "NPM", "PYPI", "HELM", "DOCKER"})
  @DisplayName("a completed scan stores the SBOM gzipped in the storage of the repo type")
  void storesTheSbomOfACompletedScan(final RepoType type) throws IOException {
    final var repo = this.seedRepo(type, uniqueRepoName("sbom"));
    final var document = document("a");

    final var sbom = this.scannedSbom(repo, document);

    assertThat(sbom.getSpecVersion()).isEqualTo("1.6");
    assertThat(sbom.getComponentCount()).isEqualTo(1);
    assertThat(sbom.getSizeBytes()).isEqualTo(document.length());
    assertThat(sbom.getStorageKey()).startsWith("sbom/" + repo.getId() + "/");
    assertThat(gunzip(fileOf(repo, sbom))).isEqualTo(document);
  }

  @Test
  @DisplayName("a newer scan replaces the SBOM, and the file of the old one is taken away")
  void aNewerScanReplacesTheSbom() throws IOException {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("sbom"));
    final var first = this.scannedSbom(repo, document("a"));
    final var firstFile = fileOf(repo, first);

    final var second = this.scannedSbom(repo, document("b"));

    assertThat(second.getId()).isEqualTo(first.getId());
    assertThat(firstFile).doesNotExist();
    assertThat(gunzip(fileOf(repo, second))).isEqualTo(document("b"));
  }

  @Test
  @DisplayName("a scan whose SBOM failed stores nothing and still completes")
  void aScanWithoutSbomStoresNothing() {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("sbom"));
    final var scan = this.completedScan(repo, "");

    this.poller.pollActiveScans();

    assertThat(this.sbomOf(repo, VERSION)).isEmpty();
    assertThat(this.scanRepository.findById(scan.getId()).orElseThrow().getStatus())
        .isEqualTo(ScanStatus.COMPLETED);
  }

  @Test
  @DisplayName("deleting the version takes its SBOM row and file")
  void deletingTheVersionTakesTheSbom() {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("sbom"));
    final var file = fileOf(repo, this.scannedSbom(repo, document("a")));

    this.events.publishEvent(
        new ArtifactVersionDeletedEvent(
            repo.getId(), RepoType.NPM.name(), repo.getName(), ARTIFACT, VERSION));

    assertThat(this.sbomOf(repo, VERSION)).isEmpty();
    assertThat(file).doesNotExist();
  }

  @Test
  @DisplayName("renaming the version keeps its SBOM under the new version")
  void renamingTheVersionKeepsTheSbom() {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("sbom"));
    final var file = fileOf(repo, this.scannedSbom(repo, document("a")));

    this.renameService.renameArtifactVersion(repo.getId(), ARTIFACT, VERSION, "1.0.1");

    assertThat(this.sbomOf(repo, VERSION)).isEmpty();
    assertThat(this.sbomOf(repo, "1.0.1")).isPresent();
    assertThat(file).exists();
  }

  @Test
  @DisplayName("deleting the repo takes every SBOM file of the repo")
  void deletingTheRepoTakesItsSbomFiles() throws Exception {
    final var repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("sbom"));
    final var file = fileOf(repo, this.scannedSbom(repo, document("a")));

    this.perform(
            delete("/api/repos/{repo}", repo.getName())
                .header(HttpHeaders.AUTHORIZATION, this.adminBearerToken()))
        .andExpect(status().isNoContent());

    assertThat(file).doesNotExist();
    assertThat(file.getParent()).doesNotExist();
  }
}
