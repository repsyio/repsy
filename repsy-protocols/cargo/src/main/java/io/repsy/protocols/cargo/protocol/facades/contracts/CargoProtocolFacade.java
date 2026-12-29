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
package io.repsy.protocols.cargo.protocol.facades.contracts;

import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.protocols.cargo.shared.crate.dtos.CrateIndexEntry;
import io.repsy.protocols.cargo.shared.crate.dtos.CrateListItem;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface CargoProtocolFacade {

  List<CrateIndexEntry> getIndexEntries(ProtocolContext context);

  /**
   * The index file of a crate the repository does not hold, as an upstream of a proxy repository
   * wrote it; empty when there is none.
   */
  default Optional<Resource> findUpstreamIndex(final ProtocolContext context) throws IOException {
    return Optional.empty();
  }

  Resource download(ProtocolContext context);

  /**
   * The {@code .crate} of {@link #download} without counting a download, for answering {@code HEAD}
   * (RPS-1465).
   */
  Resource getCrate(ProtocolContext context);

  /**
   * The length of what {@link #download} answers, which is not opened for it: used to answer {@code
   * HEAD}.
   *
   * @return a negative number when the length is not known
   */
  long getCrateLength(ProtocolContext context) throws IOException;

  void publish(ProtocolContext context, InputStream inputStream) throws IOException;

  void yank(ProtocolContext context);

  void unyank(ProtocolContext context);

  Page<CrateListItem> search(ProtocolContext context, String query, Pageable pageable);
}
