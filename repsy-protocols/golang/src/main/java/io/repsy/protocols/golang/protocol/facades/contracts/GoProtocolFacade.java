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
package io.repsy.protocols.golang.protocol.facades.contracts;

import io.repsy.libs.protocol.router.ProtocolContext;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.core.io.Resource;

public interface GoProtocolFacade {

  Resource download(ProtocolContext context) throws IOException;

  /**
   * The length of what {@link #download} answers, which is not opened for it: used to answer {@code
   * HEAD}.
   *
   * @return a negative number when the length is not known
   */
  long getContentLength(ProtocolContext context) throws IOException;

  void upload(ProtocolContext context, InputStream inputStream, long contentLength)
      throws IOException;
}
