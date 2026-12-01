///
/// Copyright 2026 the original author or authors.
///
/// Licensed under the Apache License, Version 2.0 (the "License");
/// you may not use this file except in compliance with the License.
/// You may obtain a copy of the License at
///
///      https://www.apache.org/licenses/LICENSE-2.0
///
/// Unless required by applicable law or agreed to in writing, software
/// distributed under the License is distributed on an "AS IS" BASIS,
/// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
/// See the License for the specific language governing permissions and
/// limitations under the License.
///

import { environment } from '../../../../../environments/environment';

const HTTP = 'http://';
const HTTPS = 'https://';

export function getRepoDomain(): string {
  const repoUrl = environment.repoBaseUrl;

  if (repoUrl.startsWith(HTTP)) {
    return repoUrl.substring(HTTP.length);
  }

  return repoUrl.substring(HTTPS.length);
}

/** What a digest-only repository shows where the digest of the image is not known on the page. */
export const DIGEST_PLACEHOLDER = 'sha256:<digest>';

/**
 * The reference a client pulls an image by (RPS-2784): `host/repo/image:tag`, or `host/repo/image@digest` when the
 * repository serves manifests by digest only and would refuse the tag. `tag` may be absent (the image's own page),
 * and `digest` when the page does not know it, which gives `@sha256:<digest>` for the user to fill in.
 */
export function dockerImageReference(
  repoName: string,
  imageName: string,
  options: { tag?: string; digest?: string; digestOnlyPull?: boolean } = {},
): string {
  const image = `${getRepoDomain()}/${repoName}/${imageName}`;

  if (options.digestOnlyPull) {
    return `${image}@${options.digest || DIGEST_PLACEHOLDER}`;
  }

  return options.tag ? `${image}:${options.tag}` : image;
}
