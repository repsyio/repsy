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

import { RubyConfigComponent } from './ruby-config.component';

describe('RubyConfigComponent', () => {
  it('writes the encoded credentials on one line, however long they are', () => {
    // GNU base64 wraps its output at 76 characters, and a line break in ~/.gem/credentials breaks gem push.
    const component = new RubyConfigComponent();
    component.ngOnInit();

    expect(component.markdown).toContain(
      String.raw`echo ":repsy: Basic $(echo -n '<username>:<DEPLOY_TOKEN>' | base64 | tr -d '\n')" >> ~/.gem/credentials`,
    );
  });
});
