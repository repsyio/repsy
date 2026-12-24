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
package io.repsy.os;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Consistency checks on the root {@code Dockerfile}, without building the image (no Docker needed).
 * CI is off on purpose, so these run with {@code mvn test}.
 *
 * <ul>
 *   <li>RPS-1401: everything the image persists lives under a {@code VOLUME}, so a recreated
 *       container keeps its artifacts along with its database.
 *   <li>RPS-1166: the pnpm version the image installs is the one CI and the e2e runners install.
 * </ul>
 */
@DisplayName("Dockerfile: volume paths (RPS-1401) and the pnpm pin (RPS-1166)")
class DockerfileTest {

  private static final Pattern PNPM_PIN = Pattern.compile("pnpm@(\\d+\\.\\d+\\.\\d+)\\b");

  /**
   * The repository root: the tests run with the module directory ({@code repsy-backend}) as cwd.
   */
  private static final Path ROOT = findRoot();

  private static Path findRoot() {
    final Path cwd = Path.of("").toAbsolutePath();
    for (Path dir = cwd; dir != null; dir = dir.getParent()) {
      if (Files.isRegularFile(dir.resolve("Dockerfile"))
          && Files.isRegularFile(dir.resolve("entrypoint.sh"))) {
        return dir;
      }
    }
    throw new IllegalStateException("No Dockerfile above " + cwd);
  }

  private static String read(final Path path) throws IOException {
    return Files.readString(path);
  }

  /** The final (runtime) stage: what {@code docker run} executes. */
  private static String runtimeStage() throws IOException {
    final String dockerfile = read(ROOT.resolve("Dockerfile"));
    final int start = dockerfile.lastIndexOf("\nFROM ");
    assertThat(start).as("the runtime stage's FROM").isPositive();
    return dockerfile.substring(start);
  }

  /** The value of {@code ENV <name>="..."} in the runtime stage. */
  private static String env(final String stage, final String name) {
    final Matcher m =
        Pattern.compile("^ENV\\s+" + name + "=\"?([^\"\\n]+)\"?\\s*$", Pattern.MULTILINE)
            .matcher(stage);
    assertThat(m.find()).as("ENV %s in the runtime stage", name).isTrue();
    return m.group(1);
  }

  private static List<String> volumes(final String stage) {
    final var result = new ArrayList<String>();
    final Matcher m = Pattern.compile("^VOLUME\\s++(\\S.*)$", Pattern.MULTILINE).matcher(stage);
    while (m.find()) {
      for (final String v : m.group(1).replaceAll("[\\[\\]\",]", " ").trim().split("\\s+")) {
        result.add(v);
      }
    }
    return result;
  }

  /** The directories the {@code mkdir -p} of the runtime stage creates. */
  private static List<String> createdDirs(final String stage) {
    final Matcher m = Pattern.compile("mkdir -p ([^&\\\\\\n]+)").matcher(stage);
    assertThat(m.find()).as("a mkdir -p in the runtime stage").isTrue();
    return List.of(m.group(1).trim().split("\\s+"));
  }

  private static boolean isUnder(final String path, final List<String> roots) {
    return roots.stream().anyMatch(root -> path.equals(root) || path.startsWith(root + "/"));
  }

  @Test
  @DisplayName("RPS-1401: the image default artifact storage is under a VOLUME and is created")
  void artifactStorageIsOnTheVolume() throws IOException {
    final String stage = runtimeStage();
    final String storage = env(stage, "STORAGE_BASE_PATH");

    assertThat(volumes(stage)).as("VOLUME paths").isNotEmpty();
    assertThat(isUnder(storage, volumes(stage)))
        .as("STORAGE_BASE_PATH=%s is under one of %s", storage, volumes(stage))
        .isTrue();
    assertThat(createdDirs(stage)).as("created and chowned by mkdir -p").contains(storage);
  }

  @Test
  @DisplayName("RPS-1401: the password reset directory is under a VOLUME and is created")
  void passwordResetDirIsOnTheVolume() throws IOException {
    final String stage = runtimeStage();
    final String dir = env(stage, "PASSWORD_RESET_MARKER_DIR");

    assertThat(isUnder(dir, volumes(stage))).as("%s is under a VOLUME", dir).isTrue();
    assertThat(createdDirs(stage)).contains(dir);
  }

  @Test
  @DisplayName("RPS-1401: the default H2 database file is under a VOLUME")
  void h2FileIsOnTheVolume() throws IOException {
    final String stage = runtimeStage();
    final String url = env(stage, "DB_URL");
    final Matcher m = Pattern.compile("^jdbc:h2:file:([^;]+)").matcher(url);

    assertThat(m.find()).as("the image's DB_URL is an H2 file url").isTrue();
    assertThat(isUnder(m.group(1), volumes(stage)))
        .as("the H2 file %s is under a VOLUME", m.group(1))
        .isTrue();
  }

  @Test
  @DisplayName("RPS-1401: entrypoint.sh's legacy fallback names the same default directory")
  void entrypointFallbackMatchesTheImageDefault() throws IOException {
    final String storage = env(runtimeStage(), "STORAGE_BASE_PATH");

    assertThat(read(ROOT.resolve("entrypoint.sh")))
        .contains("DEFAULT_STORAGE_DIR=\"" + storage + "\"")
        .contains("/.repsy");
  }

  @Test
  @DisplayName("RPS-2580: entrypoint.sh starts PropertiesLauncher only for jars in /app/ext")
  void entrypointLoadsExtJarsThroughThePropertiesLauncher() throws IOException {
    final String script = read(ROOT.resolve("entrypoint.sh"));

    assertThat(script)
        .contains("EXT_DIR=\"${REPSY_EXT_DIR:-/app/ext}\"")
        .contains("-Dloader.path=\"$EXT_DIR\"")
        .contains("org.springframework.boot.loader.launch.PropertiesLauncher");
    assertThat(script.lines().filter(l -> l.startsWith("exec java")).toList())
        .as("the plain start is the only top-level exec, after the launcher branch")
        .hasSize(1)
        .containsExactly("exec java -XX:-UseBASE64Intrinsics -jar app.jar $APP_ARGS");
  }

  @Test
  @DisplayName("RPS-2970: entrypoint.sh turns the migrate-storage argument into the command")
  void entrypointRunsTheStorageMigrationCommand() throws IOException {
    final String script = read(ROOT.resolve("entrypoint.sh"));

    assertThat(script)
        .contains("if [ \"${1:-}\" = \"migrate-storage\" ]; then")
        .contains("APP_ARGS=\"--repsy.storage.migration.command=true\"");
    assertThat(script.lines().filter(l -> l.strip().startsWith("exec java")).toList())
        .hasSize(2)
        .allMatch(l -> l.endsWith(" $APP_ARGS"));
  }

  @Test
  @DisplayName("RPS-2971: the image has the PostgreSQL 18 client and a restore command")
  void imageCarriesTheBackupClientAndTheRestoreCommand() throws IOException {
    assertThat(read(ROOT.resolve("Dockerfile")))
        .contains("RUN apk add --no-cache postgresql18-client");
    assertThat(read(ROOT.resolve("entrypoint.sh")))
        .contains("if [ \"${1:-}\" = \"restore\" ]; then")
        .contains("export REPSY_BACKUP_RESTORE=\"${2:-latest}\"");
  }

  @Test
  @DisplayName(
      "RPS-2646: every JVM the images start turns off the Base64 intrinsic (CVE-2026-114938)")
  void everyJvmStartTurnsOffTheBase64Intrinsic() throws IOException {
    final String script = read(ROOT.resolve("entrypoint.sh"));

    assertThat(script.lines().filter(l -> l.strip().startsWith("exec java")).toList())
        .hasSize(2)
        .allMatch(l -> l.contains("-XX:-UseBASE64Intrinsics"));
    assertThat(read(ROOT.resolve("repsy-scanner-trivy/Dockerfile")))
        .contains("ENTRYPOINT [\"java\", \"-XX:-UseBASE64Intrinsics\", \"-jar\", \"app.jar\"]");
  }

  @Test
  @DisplayName("RPS-1166: the Dockerfile pnpm pin equals CI's setup-pnpm pin and is a version")
  void dockerfilePnpmEqualsTheCiPin() throws IOException {
    final String image = pin(ROOT.resolve("Dockerfile"), "corepack prepare");
    final String ci = pin(ROOT.resolve(".github/actions/setup-pnpm/action.yml"), "npm install -g");

    assertThat(image).as("the Dockerfile's pnpm version").isEqualTo(ci);
    assertThat(read(ROOT.resolve("Dockerfile"))).doesNotContain("pnpm@latest");
  }

  @Test
  @DisplayName("RPS-1166: every e2e runner image installs the same pnpm as CI")
  void e2eRunnersUseTheCiPin() throws IOException {
    final String ci = pin(ROOT.resolve(".github/actions/setup-pnpm/action.yml"), "npm install -g");

    final var runners = new ArrayList<Path>();
    try (Stream<Path> files = Files.list(ROOT.resolve("e2e/runners"))) {
      files.filter(p -> p.getFileName().toString().endsWith(".Dockerfile")).forEach(runners::add);
    }
    int checked = 0;
    for (final Path runner : runners) {
      final Matcher m = PNPM_PIN.matcher(read(runner));
      while (m.find()) {
        assertThat(m.group(1)).as("pnpm in %s", ROOT.relativize(runner)).isEqualTo(ci);
        checked++;
      }
    }
    assertThat(checked).as("e2e runner pins found").isPositive();
  }

  @Test
  @DisplayName("RPS-1166: the frontend package.json does not pin a different pnpm")
  void frontendPackageJsonAgrees() throws IOException {
    final String ci = pin(ROOT.resolve(".github/actions/setup-pnpm/action.yml"), "npm install -g");
    final Matcher m =
        Pattern.compile("\"packageManager\"\\s*:\\s*\"pnpm@(\\d+\\.\\d+\\.\\d+)")
            .matcher(read(ROOT.resolve("repsy-frontend/package.json")));

    if (m.find()) {
      assertThat(m.group(1)).isEqualTo(ci);
    }
  }

  @Test
  @DisplayName("RPS-2497: the frontend install copies the pnpm workspace file with the lockfile")
  void frontendInstallCopiesWorkspaceFile() throws IOException {
    final String dockerfile = read(ROOT.resolve("Dockerfile"));
    final int install = dockerfile.indexOf("RUN pnpm install --frozen-lockfile");
    assertThat(install).as("the frontend pnpm install").isPositive();
    final int copy = dockerfile.lastIndexOf("\nCOPY ", install);
    final String copyLine = dockerfile.substring(copy + 1, dockerfile.indexOf('\n', copy + 1));

    assertThat(copyLine)
        .as("the COPY before the frozen install carries every config pnpm reads (overrides)")
        .contains("repsy-frontend/pnpm-lock.yaml")
        .contains("repsy-frontend/pnpm-workspace.yaml");
  }

  /** The {@code pnpm@x.y.z} version on the first line of the file that contains {@code marker}. */
  private static String pin(final Path file, final String marker) throws IOException {
    for (final String line : Files.readAllLines(file)) {
      if (!line.stripLeading().startsWith("#") && line.contains(marker)) {
        final Matcher m = PNPM_PIN.matcher(line);
        if (m.find()) {
          return m.group(1);
        }
      }
    }
    throw new AssertionError("no pinned pnpm@x.y.z on a '" + marker + "' line in " + file);
  }
}
