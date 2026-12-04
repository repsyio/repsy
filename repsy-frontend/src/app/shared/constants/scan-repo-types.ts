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

/**
 * Repo types the panel shows no vulnerability scan UI for, even when the backend's scanner lists them. A Helm
 * chart is scanned by the backend, but Trivy has no package analyser for a chart, so every scan comes back empty
 * and would read as "clean" (RPS-2823). The backend keeps the support for a later, real Helm scan.
 */
export const HIDDEN_SCAN_REPO_TYPES: ReadonlySet<string> = new Set(['HELM']);
