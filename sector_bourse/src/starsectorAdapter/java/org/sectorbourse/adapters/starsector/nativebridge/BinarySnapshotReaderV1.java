/*
 * 职责：校验 `sxb-canonical` SXBS 快照封装并读取固定宽度 bincode 载荷。
 * 边界：只提供协议安全边界与字节解码，不解释业务字段或接受 JSON。
 * 失败语义：魔数、版本、种类、长度、SHA-256、UTF-8 或截断任一错误都立即失败。
 * 线程与生命周期：调用局部不可变实例，不持有外部状态。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

final class BinarySnapshotReaderV1 {
  private static final int HEADER_BYTES = 44;
  private static final int MAX_PAYLOAD_BYTES = 16 * 1024 * 1024;

  private final byte[] source;
  private final byte[] payload;
  private int offset;

  private BinarySnapshotReaderV1(byte[] source, int payloadOffset) {
    this.source = source;
    this.payload = Arrays.copyOfRange(source, payloadOffset, source.length);
    this.offset = 0;
  }

  static BinarySnapshotReaderV1 open(int[] unsignedBytes, int expectedKind, String label) {
    if (unsignedBytes == null) {
      throw failure(label + " is missing");
    }
    byte[] source = new byte[unsignedBytes.length];
    for (int index = 0; index < source.length; index++) {
      int value = unsignedBytes[index];
      if (value < 0 || value > 255) {
        throw failure(label + " contains a non-byte value");
      }
      source[index] = (byte) value;
    }
    return open(source, expectedKind, label);
  }

  static BinarySnapshotReaderV1 open(byte[] source, int expectedKind, String label) {
    if (source == null) {
      throw failure(label + " is missing");
    }
    if (source.length < HEADER_BYTES || source.length - HEADER_BYTES > MAX_PAYLOAD_BYTES) {
      throw failure(label + " size is outside the snapshot safety boundary");
    }
    if (source[0] != 'S' || source[1] != 'X' || source[2] != 'B' || source[3] != 'S') {
      throw failure(label + " magic is invalid");
    }
    ByteBuffer header = ByteBuffer.wrap(source, 0, HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    int version = Short.toUnsignedInt(header.getShort(4));
    if (version != 1) {
      throw failure(label + " version is unsupported: " + version);
    }
    int kind = Short.toUnsignedInt(header.getShort(6));
    if (kind != expectedKind) {
      throw failure(label + " kind mismatch: expected " + expectedKind + ", got " + kind);
    }
    long declared = Integer.toUnsignedLong(header.getInt(8));
    int actual = source.length - HEADER_BYTES;
    if (declared != actual) {
      throw failure(label + " payload length mismatch");
    }
    byte[] digest;
    try {
      digest =
          MessageDigest.getInstance("SHA-256")
              .digest(Arrays.copyOfRange(source, HEADER_BYTES, source.length));
    } catch (NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException("SHA-256 is unavailable", unavailable);
    }
    byte[] expectedDigest = Arrays.copyOfRange(source, 12, HEADER_BYTES);
    if (!MessageDigest.isEqual(digest, expectedDigest)) {
      throw failure(label + " payload digest mismatch");
    }
    return new BinarySnapshotReaderV1(source, HEADER_BYTES);
  }

  int remaining() {
    return payload.length - offset;
  }

  void requireFinished(String label) {
    if (offset != payload.length) {
      throw failure(label + " has trailing bytes");
    }
  }

  boolean readBool(String label) {
    int value = readUnsignedByte(label);
    if (value != 0 && value != 1) {
      throw failure(label + " boolean is invalid");
    }
    return value == 1;
  }

  int readI32(String label) {
    requireAvailable(4, label);
    int value = ByteBuffer.wrap(payload, offset, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
    offset += 4;
    return value;
  }

  long readU32(String label) {
    int value = readI32(label);
    return Integer.toUnsignedLong(value);
  }

  long readI64(String label) {
    requireAvailable(8, label);
    long value = ByteBuffer.wrap(payload, offset, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
    offset += 8;
    return value;
  }

  long readU64(String label) {
    long value = readI64(label);
    if (value < 0L) {
      throw failure(label + " exceeds signed long");
    }
    return value;
  }

  Long readOptionI64(String label) {
    int tag = readUnsignedByte(label + " option");
    if (tag == 0) {
      return null;
    }
    if (tag != 1) {
      throw failure(label + " option tag is invalid");
    }
    return Long.valueOf(readI64(label));
  }

  Long readOptionU64(String label) {
    int tag = readUnsignedByte(label + " option");
    if (tag == 0) {
      return null;
    }
    if (tag != 1) {
      throw failure(label + " option tag is invalid");
    }
    return Long.valueOf(readU64(label));
  }

  String readString(String label) {
    long length = readU64(label + " length");
    if (length > remaining() || length > Integer.MAX_VALUE) {
      throw failure(label + " length is outside the payload");
    }
    int count = (int) length;
    byte[] bytes = Arrays.copyOfRange(payload, offset, offset + count);
    offset += count;
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes))
          .toString();
    } catch (CharacterCodingException invalid) {
      throw failure(label + " UTF-8 is invalid");
    }
  }

  String readOptionString(String label) {
    int tag = readUnsignedByte(label + " option");
    if (tag == 0) {
      return null;
    }
    if (tag != 1) {
      throw failure(label + " option tag is invalid");
    }
    return readString(label);
  }

  int readCount(int minimumBytesPerItem, String label) {
    long count = readU64(label + " count");
    int minimum = Math.max(1, minimumBytesPerItem);
    if (count > Integer.MAX_VALUE) {
      throw failure(label + " count exceeds int");
    }
    if (count * (long) minimum > remaining()) {
      throw failure(label + " count exceeds remaining payload");
    }
    return (int) count;
  }

  byte[] readBytes(String label) {
    int count = readCount(1, label);
    byte[] bytes = Arrays.copyOfRange(payload, offset, offset + count);
    offset += count;
    return bytes;
  }

  private int readUnsignedByte(String label) {
    requireAvailable(1, label);
    return payload[offset++] & 0xff;
  }

  private void requireAvailable(int count, String label) {
    if (count < 0 || count > remaining()) {
      throw failure(label + " is truncated");
    }
  }

  private static IllegalArgumentException failure(String message) {
    return new IllegalArgumentException(message);
  }
}
