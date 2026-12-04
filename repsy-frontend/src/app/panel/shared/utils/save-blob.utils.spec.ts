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

import { saveBlob } from './save-blob.utils';

describe('saveBlob', () => {
  it('clicks a download link to the file and releases its URL', () => {
    const click = spyOn(HTMLAnchorElement.prototype, 'click');
    spyOn(URL, 'createObjectURL').and.returnValue('blob:sbom');
    const revoke = spyOn(URL, 'revokeObjectURL');

    saveBlob(new Blob(['{}']), 'lib-1.0.cdx.json');

    const link = click.calls.mostRecent().object as HTMLAnchorElement;
    expect(link.download).toBe('lib-1.0.cdx.json');
    expect(link.href).toBe('blob:sbom');
    expect(revoke).toHaveBeenCalledWith('blob:sbom');
  });
});
