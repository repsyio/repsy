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
package io.repsy.os.server.shared.multipart;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.repsy.os.server.protocols.helm.ui.facades.HelmApiFacade;
import io.repsy.os.server.protocols.nuget.ui.facades.NuGetApiFacade;
import io.repsy.os.server.protocols.pypi.ui.facades.PypiApiFacade;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import jakarta.servlet.ServletContext;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.SequenceInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * With the storage encryption on, a multipart upload leaves no plaintext on disk, neither while the
 * body is still arriving nor after the answer (RPS-2973). The upload is sent over a real socket to
 * a real Tomcat, held back just before the end of its file, and the temporary directories (the
 * JVM's, where the encrypted parts go, and the servlet context's, where Tomcat writes the parts it
 * parses itself) are read then: any window of the uploaded bytes found there is a part on disk in
 * plaintext.
 */
@TestPropertySource(
    properties = {
      "repsy.storage.encryption.enabled=true",
      "MULTIPART_MAX_FILE_SIZE=2MB",
      "MULTIPART_MAX_REQUEST_SIZE=2MB",
    })
@DisplayName(
    "Multipart uploads keep no plaintext on disk with the storage encryption on (RPS-2973)")
class EncryptedMultipartUploadIT extends AbstractMultipartLimitIT {

  private static final int PROTOCOL_PORT = freePort();
  private static final int API_PORT_OF_CONTEXT = freePort();

  private static final String BOUNDARY = "rps2973" + UUID.randomUUID().toString().replace("-", "");
  private static final String ENCRYPTED_PREFIX = "repsy-multipart-";

  /** The size of the file of an upload; incompressible, so a package is about as large. */
  private static final int FILE_BYTES = 640 * 1024;

  /** The bytes of the file held back while the directories are read. */
  private static final int HELD_BACK = 2048;

  /** On disk by the time the directories are read: what arrived, less the writer's buffers. */
  private static final long ON_DISK = FILE_BYTES / 2L;

  private static final int WINDOW = 64;
  private static final Duration TIMEOUT = Duration.ofSeconds(60);

  @Autowired private ServletContext servletContext;
  @Autowired private NuGetApiFacade nugetApiFacade;
  @Autowired private PypiApiFacade pypiApiFacade;
  @Autowired private HelmApiFacade helmApiFacade;

  private final HttpClient client =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  @DynamicPropertySource
  static void registerPortsOfThisContext(final DynamicPropertyRegistry registry) {
    registerPorts(registry, PROTOCOL_PORT, API_PORT_OF_CONTEXT);
  }

  @Test
  @DisplayName("a NuGet push")
  void nugetPush() throws Exception {
    final var target =
        this.newTarget(RepoType.NUGET, "mp-enc-nuget", this.nugetApiFacade::createRepo);
    final var id = "Repsy.Multipart" + UUID.randomUUID().toString().replace("-", "");
    final var body = new Body().file("package", id + ".1.0.0.nupkg", nupkg(id));

    final var outcome = this.uploadHeldBack("PUT", "/%s/v3/package", target, body);

    assertThat(outcome.status()).isEqualTo(201);
    outcome.assertNoPlaintext(body.secrets());
  }

  @Test
  @DisplayName("a PyPI upload, its form fields included")
  void pypiUpload() throws Exception {
    final var target = this.newTarget(RepoType.PYPI, "mp-enc-pypi", this.pypiApiFacade::createRepo);
    final var wheel = noise(FILE_BYTES);
    final var description = ("secret description " + UUID.randomUUID()).getBytes(UTF_8);
    final var body =
        new Body()
            .field(":action", "file_upload".getBytes(UTF_8))
            .field("name", "mp-enc".getBytes(UTF_8))
            .field("version", "1.0.0".getBytes(UTF_8))
            .field("requires_python", ">=3.9".getBytes(UTF_8))
            .field("sha256_digest", sha256Hex(wheel).getBytes(UTF_8))
            .secretField("description", description)
            .file("content", "mp_enc-1.0.0-py3-none-any.whl", wheel);

    final var outcome = this.uploadHeldBack("POST", "/%s/", target, body);

    assertThat(outcome.status()).isEqualTo(200);
    outcome.assertNoPlaintext(body.secrets());
  }

  @Test
  @DisplayName("a classic Helm chart push")
  void helmPush() throws Exception {
    final var target = this.newTarget(RepoType.HELM, "mp-enc-helm", this.helmApiFacade::createRepo);
    final var body =
        new Body().file("chart", "enc-chart-1.0.0.tgz", chartArchive("enc-chart", FILE_BYTES));

    final var outcome = this.uploadHeldBack("POST", "/%s/api/charts", target, body);

    assertThat(outcome.status()).isEqualTo(201);
    outcome.assertNoPlaintext(body.secrets());
  }

  @Test
  @DisplayName("a chart just under the configured limit is accepted")
  void acceptsUnderTheLimit() {
    assertThat(this.pushChart(PROTOCOL_PORT, 1900 * 1024)).isEqualTo(201);
  }

  @Test
  @DisplayName("a chart over the configured limit is answered 413, and leaves no file behind")
  void refusesOverTheLimit() throws IOException {
    final var before = this.encryptedParts();

    assertThat(this.pushChart(PROTOCOL_PORT, 3 * 1024 * 1024)).isEqualTo(413);
    assertThat(this.encryptedParts()).isSubsetOf(before);
  }

  /**
   * Sends {@code body}, holds back its last {@link #HELD_BACK} file bytes until the directories are
   * read, then lets it finish.
   */
  private Outcome uploadHeldBack(
      final String method, final String pathTemplate, final Target target, final Body body)
      throws Exception {

    final var before = this.files();
    final var reached = new CountDownLatch(1);
    final var release = new CountDownLatch(1);
    final var bytes = body.bytes();
    final int holdAt = body.fileEnd() - HELD_BACK;
    final InputStream stream =
        new SequenceInputStream(
            Collections.enumeration(
                List.of(
                    new ByteArrayInputStream(bytes, 0, holdAt),
                    new Gate(reached, release),
                    new ByteArrayInputStream(bytes, holdAt, bytes.length - holdAt))));
    final var request =
        HttpRequest.newBuilder(
                new URI(
                    "http",
                    null,
                    "localhost",
                    PROTOCOL_PORT,
                    pathTemplate.formatted(target.repoName()),
                    null,
                    null))
            .header(HttpHeaders.AUTHORIZATION, target.token())
            .header(HttpHeaders.CONTENT_TYPE, "multipart/form-data; boundary=" + BOUNDARY)
            .method(method, HttpRequest.BodyPublishers.ofInputStream(() -> stream))
            .timeout(TIMEOUT)
            .build();

    final var response = this.client.sendAsync(request, HttpResponse.BodyHandlers.discarding());
    final Map<Path, byte[]> during;

    try {
      assertThat(reached.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
      await()
          .atMost(TIMEOUT)
          .until(() -> this.newFiles(before).values().stream().anyMatch(b -> b.length >= ON_DISK));
      during = this.newFiles(before);
    } finally {
      release.countDown();
    }

    final int status;

    try (stream) {
      status = response.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS).statusCode();
    }
    return new Outcome(status, during, this.newFiles(before));
  }

  /** What was on disk during and after an upload. */
  private record Outcome(int status, Map<Path, byte[]> during, Map<Path, byte[]> after) {

    void assertNoPlaintext(final List<byte[]> secrets) {
      for (final var secret : secrets) {
        assertThat(this.during.values())
            .as("no plaintext while the upload arrives")
            .noneMatch(bytes -> contains(bytes, secret));
        assertThat(this.after.values())
            .as("no plaintext after the answer")
            .noneMatch(bytes -> contains(bytes, secret));
      }
      assertThat(this.during.keySet())
          .as("the upload is on disk, encrypted, while it arrives")
          .anyMatch(p -> p.getFileName().toString().startsWith(ENCRYPTED_PREFIX));

      assertThat(this.during.keySet())
          .as("the encrypted parts are deleted with the request")
          .filteredOn(p -> p.getFileName().toString().startsWith(ENCRYPTED_PREFIX))
          .noneMatch(Files::exists);
    }
  }

  /** Blocks its first read until the test has read the directories, then ends. */
  private static final class Gate extends InputStream {

    private final CountDownLatch reached;
    private final CountDownLatch release;

    Gate(final CountDownLatch reached, final CountDownLatch release) {
      this.reached = reached;
      this.release = release;
    }

    @Override
    public int read() throws IOException {
      this.reached.countDown();

      try {
        if (!this.release.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
          throw new IOException("the test never released the upload");
        }
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new InterruptedIOException("interrupted while held back");
      }
      return -1;
    }
  }

  /** A multipart body; the windows of its secret parts are what must not be found on disk. */
  private static final class Body {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final List<byte[]> secrets = new ArrayList<>();
    private int fileEnd = -1;

    Body field(final String name, final byte[] value) {
      this.part(name, null, value);
      return this;
    }

    Body secretField(final String name, final byte[] value) {
      this.secrets.add(value);
      return this.field(name, value);
    }

    Body file(final String name, final String fileName, final byte[] content) {
      this.part(name, fileName, content);
      this.fileEnd = this.out.size() - 2;
      this.secrets.add(Arrays.copyOf(content, WINDOW));
      this.secrets.add(
          Arrays.copyOfRange(content, content.length / 2, content.length / 2 + WINDOW));
      return this;
    }

    private void part(final String name, final String fileName, final byte[] content) {
      final var disposition =
          fileName == null
              ? "form-data; name=\"%s\"".formatted(name)
              : "form-data; name=\"%s\"; filename=\"%s\"".formatted(name, fileName);
      this.out.writeBytes(
          "--%s\r\nContent-Disposition: %s\r\n\r\n"
              .formatted(BOUNDARY, disposition)
              .getBytes(UTF_8));
      this.out.writeBytes(content);
      this.out.writeBytes("\r\n".getBytes(UTF_8));
    }

    byte[] bytes() {
      final var copy = new ByteArrayOutputStream();
      copy.writeBytes(this.out.toByteArray());
      copy.writeBytes("--%s--\r\n".formatted(BOUNDARY).getBytes(UTF_8));
      return copy.toByteArray();
    }

    int fileEnd() {
      return this.fileEnd;
    }

    List<byte[]> secrets() {
      return this.secrets;
    }
  }

  /**
   * The files a part could be written to: those of the JVM's temporary directory, where the
   * encrypted parts go (not its subdirectories, which belong to other users and tools), and all of
   * the servlet context's, where Tomcat writes the parts it parses itself.
   */
  private Set<Path> files() throws IOException {
    final var all = new HashSet<Path>();
    final var contextTemp = (File) this.servletContext.getAttribute(ServletContext.TEMPDIR);

    try (Stream<Path> list = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
      list.filter(Files::isRegularFile).forEach(all::add);
    }
    try (Stream<Path> walk = Files.walk(contextTemp.toPath())) {
      walk.filter(Files::isRegularFile).forEach(all::add);
    }
    return all;
  }

  private Map<Path, byte[]> newFiles(final Set<Path> before) throws IOException {
    final var found = new HashMap<Path, byte[]>();

    for (final var file : this.files()) {
      if (!before.contains(file)) {
        readIfStillThere(file, found);
      }
    }
    return found;
  }

  private Set<Path> encryptedParts() throws IOException {
    final var parts = new HashSet<Path>();

    for (final var file : this.files()) {
      if (file.getFileName().toString().startsWith(ENCRYPTED_PREFIX)) {
        parts.add(file);
      }
    }
    return parts;
  }

  private static void readIfStillThere(final Path file, final Map<Path, byte[]> into) {
    try {
      into.put(file, Files.readAllBytes(file));
    } catch (final IOException _) {
      // deleted in between, or not readable by this user: not a part of this upload
    }
  }

  private static boolean contains(final byte[] haystack, final byte[] needle) {
    for (int i = 0; i + needle.length <= haystack.length; i++) {
      if (Arrays.equals(haystack, i, i + needle.length, needle, 0, needle.length)) {
        return true;
      }
    }
    return false;
  }

  private static byte[] noise(final int size) {
    final var bytes = new byte[size];
    new Random(size).nextBytes(bytes);
    return bytes;
  }

  private static String sha256Hex(final byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  private static byte[] nupkg(final String id) throws IOException {
    final var nuspec =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <package xmlns="http://schemas.microsoft.com/packaging/2013/05/nuspec.xsd">
          <metadata>
            <id>%s</id>
            <version>1.0.0</version>
            <authors>Repsy</authors>
            <description>multipart fixture</description>
          </metadata>
        </package>
        """
            .formatted(id);
    final var out = new ByteArrayOutputStream();

    try (final var zip = new ZipOutputStream(out)) {
      zip.putNextEntry(new ZipEntry(id + ".nuspec"));
      zip.write(nuspec.getBytes(UTF_8));
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry("lib/net8.0/" + id + ".dll"));
      zip.write(noise(FILE_BYTES));
      zip.closeEntry();
    }
    return out.toByteArray();
  }
}
