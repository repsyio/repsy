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
package io.repsy.protocols.nuget.protocol.facades.contracts;

import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.protocols.nuget.shared.dtos.NuGetAutocompleteResponse;
import io.repsy.protocols.nuget.shared.dtos.NuGetRegistrationIndexResponse;
import io.repsy.protocols.nuget.shared.dtos.NuGetRegistrationLeafResponse;
import io.repsy.protocols.nuget.shared.dtos.NuGetSearchResponse;
import io.repsy.protocols.nuget.shared.dtos.NuGetServiceIndexResponse;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;
import tools.jackson.databind.node.ObjectNode;

public interface NuGetProtocolFacade {

  void publish(ProtocolContext context, InputStream inputStream) throws IOException;

  void unlistVersion(ProtocolContext context) throws IOException;

  void relistVersion(ProtocolContext context) throws IOException;

  NuGetServiceIndexResponse getServiceIndex(ProtocolContext context, String baseUrl);

  /**
   * @param semVer2 whether the client opted in to SemVer 2.0.0 versions ({@code
   *     semVerLevel=2.0.0}); when it did not, SemVer 2.0.0-only versions, and the packages that
   *     only have such versions, are left out
   */
  NuGetSearchResponse search(
      ProtocolContext context,
      String q,
      int skip,
      int take,
      boolean prerelease,
      boolean semVer2,
      String baseUrl);

  NuGetAutocompleteResponse autocomplete(
      ProtocolContext context,
      String q,
      @Nullable String id,
      int skip,
      int take,
      boolean prerelease,
      boolean semVer2);

  NuGetRegistrationIndexResponse getRegistrationIndex(ProtocolContext context, String baseUrl);

  NuGetRegistrationLeafResponse getRegistrationLeaf(ProtocolContext context, String baseUrl);

  Resource downloadNuPackage(ProtocolContext context);

  /**
   * The {@code .nupkg} of {@link #downloadNuPackage} without counting a download, for answering
   * {@code HEAD} (RPS-1465). The resource is lazy: nothing is read from storage until it is
   * streamed.
   *
   * @throws io.repsy.core.error_handling.exceptions.ItemNotFoundException when there is no such
   *     package file
   */
  Resource getNuPackage(ProtocolContext context);

  /**
   * The length of what {@link #downloadNuPackage} would answer, without opening it.
   *
   * @return a negative number when the length is not known
   */
  default long getNuPackageLength(final ProtocolContext context) throws IOException {
    return this.getNuPackage(context).contentLength();
  }

  Resource downloadNuspec(ProtocolContext context);

  List<String> getPackageVersions(ProtocolContext context);

  /**
   * The registration index of a package only an upstream has, with the links of this repository.
   * The pages of a large package are named in it and asked for on their own.
   *
   * @return empty when there is no such package, or the repository has it itself
   */
  default Optional<ObjectNode> findUpstreamRegistrationIndex(
      final ProtocolContext context, final String baseUrl) throws IOException {
    return Optional.empty();
  }

  /**
   * A page {@link #findUpstreamRegistrationIndex} names.
   *
   * @param number The number of the page in the index, from 0
   */
  default Optional<ObjectNode> findUpstreamRegistrationPage(
      final ProtocolContext context, final int number, final String baseUrl) throws IOException {
    return Optional.empty();
  }

  /** The registration leaf of a version only an upstream has. */
  default Optional<ObjectNode> findUpstreamRegistrationLeaf(
      final ProtocolContext context, final String baseUrl) throws IOException {
    return Optional.empty();
  }
}
