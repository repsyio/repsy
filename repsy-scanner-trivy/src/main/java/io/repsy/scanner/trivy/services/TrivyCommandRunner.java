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
package io.repsy.scanner.trivy.services;

import java.nio.file.Path;
import java.util.List;

/**
 * Runs one trivy command line. Tests replace it by a fake.
 *
 * <p>The standard output goes to a file, never to the heap: the report of a large image is bigger
 * than the heap of the scanner (RPS-2889). Read it as a stream.
 */
public interface TrivyCommandRunner {

  /**
   * @param stdout the file that receives the standard output; it is overwritten
   * @throws io.repsy.scanner.trivy.errors.TrivyTimeoutException when the command runs longer than
   *     {@code timeoutSeconds}
   * @throws io.repsy.scanner.trivy.errors.TrivyScanException when the command cannot be started or
   *     exits with a non-zero code
   */
  void run(List<String> command, long timeoutSeconds, Path stdout);
}
