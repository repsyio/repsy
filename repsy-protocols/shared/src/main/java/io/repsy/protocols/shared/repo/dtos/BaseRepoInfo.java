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
package io.repsy.protocols.shared.repo.dtos;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.List;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;
import org.jspecify.annotations.Nullable;

@Data
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
// The no-args constructor (Jackson, MapStruct) leaves id, storageKey, name and type to be set
// afterwards; every reader gets them populated.
@SuppressWarnings("NullAway.Init")
public class BaseRepoInfo<I> {
  private @JsonIgnore I id;
  private UUID storageKey;
  private String name;
  private @Nullable String description;
  private long diskUsage;
  private boolean privateRepo;
  private @Nullable Boolean snapshots;
  private @Nullable Boolean releases;
  private boolean allowOverride;
  private boolean securityScanEnabled;
  private boolean pgpVerifyAllSignaturesEnabled;

  /** Defaults to {@code true} like the column, so a hand-built info does not switch it off. */
  @Builder.Default private boolean pgpKeyServerLookupEnabled = true;

  /** Docker only: a manifest is served by digest, never by tag (RPS-2784). */
  private boolean digestOnlyPull;

  /**
   * Whether the repo keeps SBOMs (RPS-2837): the ones shipped with a package and the ones a scan
   * makes. Defaults to {@code true} like the column, so a hand-built info does not switch it off.
   */
  @Builder.Default private boolean sbomEnabled = true;

  /** Which version names an upload may use (RPS-2785); {@code NONE} accepts any. */
  @Builder.Default private VersionPolicy versionPolicy = VersionPolicy.NONE;

  /** The calver.org format of {@code CALVER}, or the pattern of {@code REGEX}; null otherwise. */
  private @Nullable String versionPattern;

  /** Docker only: tags such as {@code latest} that the version policy never checks (RPS-2785). */
  @Builder.Default private List<String> versionPolicyExemptTags = List.of();

  private RepoType type;
}
