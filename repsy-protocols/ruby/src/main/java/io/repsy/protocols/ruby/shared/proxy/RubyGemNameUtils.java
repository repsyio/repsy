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
package io.repsy.protocols.ruby.shared.proxy;

import io.repsy.protocols.ruby.shared.utils.GemFilenameCandidates;
import java.util.List;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;

/** The names of gems an upstream may be asked for. */
@UtilityClass
public class RubyGemNameUtils {

  private static final Pattern NAME = Pattern.compile("\\w[\\w.-]{0,254}");
  private static final int MAX_CANDIDATES = 5;

  /** Whether it is a gem name; anything else is not asked for upstream. */
  public static boolean isName(final String name) {
    return NAME.matcher(name).matches();
  }

  /**
   * The names a {@code <name>-<version>[-<platform>].gem} file may belong to, the longest first:
   * the name, the version and the platform can all hold dashes, so only the index can tell.
   *
   * @return empty for something that is not the name of such a file
   */
  public static List<String> candidatesOf(final String filename) {

    if (!isName(filename)) {
      return List.of();
    }

    return GemFilenameCandidates.split(filename).stream()
        .map(GemFilenameCandidates.Candidate::name)
        .distinct()
        .limit(MAX_CANDIDATES)
        .toList();
  }
}
