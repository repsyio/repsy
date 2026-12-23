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
package io.repsy.os.server.protocols.nuget.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.nuget.shared.storage.NuGetStorageService;
import io.repsy.os.shared.usage.services.UsageUpdateService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockPart;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * RPS-2953: a NuGet push spools the package to a temporary file that is encrypted with a key held
 * only in memory, so the package is never on the disk in plaintext.
 *
 * <p>The test looks into the temporary directory while the push runs, at the moment the package is
 * written to the storage (the spool is complete then), and again after the push. It has the bean
 * overrides of {@link NuGetPublishProtocolIT}, so the two share one application context.
 */
@DisplayName("NuGet push keeps no plaintext temporary file (RPS-2953)")
class NuGetEncryptedTempFileIT extends AbstractIT {

  private static final String PUSH_PATH = "/{repo}/v3/package";
  private static final String SPOOL_PREFIX = "repsy-upload-";
  private static final int WINDOW = 64;

  @MockitoBean private UsageUpdateService usageUpdateService;

  /** A spy that calls through: it only looks into the temporary directory before the write. */
  @MockitoSpyBean private NuGetStorageService nugetStorageService;

  private static Path tempDir() {
    return Path.of(System.getProperty("java.io.tmpdir"));
  }

  /** The spool files in the temporary directory, with their bytes. */
  private static Map<Path, byte[]> spoolFiles() throws IOException {
    final var files = new HashMap<Path, byte[]>();

    try (final Stream<Path> list = Files.list(tempDir())) {
      for (final var file : list.filter(NuGetEncryptedTempFileIT::isSpool).toList()) {
        readIfStillThere(file, files);
      }
    }
    return files;
  }

  private static boolean isSpool(final Path file) {
    return file.getFileName().toString().startsWith(SPOOL_PREFIX);
  }

  /** Another test of the same JVM may delete its spool while this one lists the directory. */
  private static void readIfStillThere(final Path file, final Map<Path, byte[]> into) {
    try {
      into.put(file, Files.readAllBytes(file));
    } catch (final IOException _) {
      // gone in between: it is not this push's file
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

  private static byte[] nupkg(final String id) throws IOException {
    final var nuspec =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <package xmlns="http://schemas.microsoft.com/packaging/2013/05/nuspec.xsd">
          <metadata>
            <id>%s</id>
            <version>1.0.0</version>
            <authors>Repsy</authors>
            <description>encrypted temp fixture</description>
          </metadata>
        </package>
        """
            .formatted(id);
    final var out = new ByteArrayOutputStream();

    try (final var zip = new ZipOutputStream(out)) {
      zip.putNextEntry(FixtureZipEntry.named(id + ".nuspec"));
      zip.write(nuspec.getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
      zip.putNextEntry(FixtureZipEntry.named("lib/net8.0/" + id + ".dll"));
      zip.write(("assembly of " + id).repeat(1_000).getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }
    return out.toByteArray();
  }

  @Test
  @DisplayName("the spooled package is ciphertext during the push and gone after it")
  void noPlaintextSpool() throws Exception {
    final var id = "Repsy.EncryptedTemp" + UUID.randomUUID().toString().replace("-", "");
    final var nupkg = nupkg(id);
    final var head = Arrays.copyOf(nupkg, WINDOW);
    final var midPush = new ArrayList<Map<Path, byte[]>>();

    doAnswer(
            invocation -> {
              midPush.add(spoolFiles());
              return invocation.callRealMethod();
            })
        .when(this.nugetStorageService)
        .writePackage(any(), any(), any(), any(), any());

    final var repo = this.seedRepo(RepoType.NUGET, uniqueRepoName("nuget-enc"));
    final var response =
        this.mockMvc
            .perform(
                multipart(HttpMethod.PUT, PUSH_PATH, repo.getName())
                    .part(new MockPart("package", "package.nupkg", nupkg))
                    .header(AUTHORIZATION, this.adminProtocolBearerToken())
                    .with(protocolPort()))
            .andReturn()
            .getResponse();

    assertThat(response.getStatus()).isEqualTo(201);
    assertThat(midPush).hasSize(1);

    final var seen = midPush.getFirst();
    final List<Path> sameSize =
        seen.entrySet().stream()
            .filter(e -> e.getValue().length == nupkg.length)
            .map(Map.Entry::getKey)
            .toList();

    assertThat(sameSize).as("the spool of this push, with the size of the package").isNotEmpty();
    assertThat(seen.values()).noneMatch(bytes -> contains(bytes, head));
    assertThat(spoolFiles().values()).noneMatch(bytes -> contains(bytes, head));
    assertThat(sameSize).as("deleted after the push").noneMatch(Files::exists);
  }
}
