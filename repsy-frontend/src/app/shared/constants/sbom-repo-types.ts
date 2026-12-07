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

/**
 * Repo types whose uploads can carry an SBOM the publisher made (RPS-2816). The SBOM setting is shown for them even
 * when the scanner does not support the type, because the setting also turns the capture of those SBOMs off.
 */
export const PUBLISHED_SBOM_REPO_TYPES: ReadonlySet<string> = new Set(['MAVEN', 'PYPI', 'DOCKER']);
