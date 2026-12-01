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
import { dockerImageReference, getRepoDomain } from './docker-repo-util';

describe('getRepoDomain', () => {
  const originalRepoBaseUrl = environment.repoBaseUrl;

  afterEach(() => {
    environment.repoBaseUrl = originalRepoBaseUrl;
  });

  it('strips the http scheme', () => {
    environment.repoBaseUrl = 'http://localhost:9090';

    expect(getRepoDomain()).toBe('localhost:9090');
  });

  it('strips the https scheme', () => {
    environment.repoBaseUrl = 'https://repo.example.com';

    expect(getRepoDomain()).toBe('repo.example.com');
  });

  it('keeps a non-default port, so the snippets follow the stack they are shown on', () => {
    environment.repoBaseUrl = 'http://localhost:15090';

    expect(getRepoDomain()).toBe('localhost:15090');
  });
});

// RPS-2784: a digest-only repository refuses a pull by tag, so the snippets pull by digest.
describe('dockerImageReference', () => {
  const originalRepoBaseUrl = environment.repoBaseUrl;
  const digest = 'sha256:' + 'a'.repeat(64);

  beforeEach(() => {
    environment.repoBaseUrl = 'https://repo.example.com';
  });

  afterEach(() => {
    environment.repoBaseUrl = originalRepoBaseUrl;
  });

  it('pulls by tag when the repository serves tags', () => {
    expect(dockerImageReference('my-repo', 'app', { tag: 'v1', digest })).toBe('repo.example.com/my-repo/app:v1');
  });

  it('names the image alone when there is no tag', () => {
    expect(dockerImageReference('my-repo', 'app')).toBe('repo.example.com/my-repo/app');
  });

  it('pulls by the digest when the repository serves digests only', () => {
    expect(dockerImageReference('my-repo', 'app', { tag: 'v1', digest, digestOnlyPull: true })).toBe(
      `repo.example.com/my-repo/app@${digest}`,
    );
  });

  it('leaves a digest placeholder when the page does not know the digest', () => {
    expect(dockerImageReference('my-repo', 'app', { tag: 'v1', digestOnlyPull: true })).toBe(
      'repo.example.com/my-repo/app@sha256:<digest>',
    );
  });
});
