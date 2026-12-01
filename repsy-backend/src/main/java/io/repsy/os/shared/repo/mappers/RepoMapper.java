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
package io.repsy.os.shared.repo.mappers;

import io.repsy.os.generated.model.RepoListInfo;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.os.shared.repo.entities.Repo;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface RepoMapper {

  @Mapping(target = "storageKey", source = "id")
  RepoInfo toRepoInfo(Repo repo);

  RepoListInfo toRepoListInfo(Repo repo);

  /** The Docker tags the version policy never checks, stored comma-separated (RPS-2785). */
  default List<String> toExemptTags(final @Nullable String tags) {
    if (tags == null || tags.isBlank()) {
      return List.of();
    }

    return List.of(tags.split(","));
  }
}
