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
package io.repsy.libs.storage.gateway.encryption.strategies;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.jspecify.annotations.Nullable;

/**
 * The locks of a repository whose objects a rekey moves to their new names (RPS-2952). A write and
 * the move of the same object take the lock of its stored path, so a move never writes back content
 * that a newer write replaced. A delete takes the whole repository, so a move never brings back an
 * object, or a directory, that it deleted. The locks are taken only while the repository is rekeyed
 * and only in this process: the application runs on a single node.
 */
final class RekeyLocks {

  /** What a caller holds; closing it releases the locks. */
  @FunctionalInterface
  interface Held extends AutoCloseable {

    /** Nothing held: the repository is not rekeyed. */
    Held NONE = () -> {};

    @Override
    void close();
  }

  private final Map<UUID, ReentrantReadWriteLock> repoLocks = new ConcurrentHashMap<>();
  private final Map<String, PathLock> pathLocks = new ConcurrentHashMap<>();

  /** Locks one object of the repository against its move and the deletes of the repository. */
  Held lockObject(final UUID repoId, final String path) {
    final var repoLock = this.repoLock(repoId).readLock();
    repoLock.lock();

    final var pathLock = this.pathLocks.compute(path, (_, held) -> PathLock.retain(held));
    pathLock.lock.lock();

    return () -> {
      pathLock.lock.unlock();
      this.pathLocks.computeIfPresent(path, (_, held) -> held.release());
      repoLock.unlock();
    };
  }

  /** Locks the whole repository, for a delete. */
  Held lockRepo(final UUID repoId) {
    final var lock = this.repoLock(repoId).writeLock();
    lock.lock();

    return lock::unlock;
  }

  /** The number of paths locked now, for the tests: a released lock is not kept. */
  int lockedPaths() {
    return this.pathLocks.size();
  }

  private ReentrantReadWriteLock repoLock(final UUID repoId) {
    return this.repoLocks.computeIfAbsent(repoId, _ -> new ReentrantReadWriteLock());
  }

  /** The lock of one path and the number of callers that hold or wait for it. */
  private static final class PathLock {

    private final ReentrantLock lock = new ReentrantLock();
    private int holders;

    static PathLock retain(final @Nullable PathLock held) {
      final var pathLock = held == null ? new PathLock() : held;
      pathLock.holders++;
      return pathLock;
    }

    @Nullable PathLock release() {
      this.holders--;
      return this.holders == 0 ? null : this;
    }
  }
}
