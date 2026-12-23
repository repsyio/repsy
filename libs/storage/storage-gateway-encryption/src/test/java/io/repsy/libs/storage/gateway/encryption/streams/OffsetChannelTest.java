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
package io.repsy.libs.storage.gateway.encryption.streams;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.SeekableByteChannel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Offset channel")
class OffsetChannelTest {

  private OffsetChannel channel;

  @BeforeEach
  void setUp() throws IOException {
    final var stored =
        new CountingResource(new byte[] {0, 1, 2, 3, 4, 5, 6, 7, 8, 9}, true).readableChannel();
    this.channel = new OffsetChannel((SeekableByteChannel) stored, 4);
  }

  @Test
  @DisplayName("reads the bytes after the offset at its own positions")
  void readsAfterTheOffset() throws IOException {
    final var target = ByteBuffer.allocate(2);

    this.channel.position(3);

    assertThat(this.channel.read(target)).isEqualTo(2);
    assertThat(target.array()).containsExactly(7, 8);
    assertThat(this.channel.position()).isEqualTo(5);
    assertThat(this.channel.size()).isEqualTo(6);
    assertThat(this.channel.read(ByteBuffer.allocate(4))).isEqualTo(1);
    assertThat(this.channel.read(ByteBuffer.allocate(4))).isEqualTo(-1);
  }

  @Test
  @DisplayName("refuses writes, a negative position and use after close")
  void refusesMisuse() throws IOException {
    final var source = ByteBuffer.allocate(1);

    assertThatThrownBy(() -> this.channel.write(source))
        .isInstanceOf(NonWritableChannelException.class);
    assertThatThrownBy(() -> this.channel.truncate(1))
        .isInstanceOf(NonWritableChannelException.class);
    assertThatThrownBy(() -> this.channel.position(-1))
        .isInstanceOf(IllegalArgumentException.class);

    this.channel.close();

    assertThat(this.channel.isOpen()).isFalse();
    assertThatThrownBy(() -> this.channel.read(source)).isInstanceOf(ClosedChannelException.class);
    assertThatThrownBy(this.channel::position).isInstanceOf(ClosedChannelException.class);
  }
}
