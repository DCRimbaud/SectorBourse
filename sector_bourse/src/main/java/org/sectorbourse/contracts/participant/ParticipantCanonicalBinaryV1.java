/*
 * 职责：为参与者市场上下文提供不依赖 java.io 的严格二进制读写和 Base64 包装。
 * 边界：UTF 编码保持 DataOutputStream.writeUTF 的 modified UTF-8 字节格式，读取拒绝截断和非法编码。
 * 失败语义：长度、索引、补位或 UTF 编码非法时抛出 IllegalArgumentException，不进行宽松修复。
 * 最近修改：2026-12-09 22:15:00 +08:00。
 */
package org.sectorbourse.contracts.participant;

import java.util.Arrays;
import org.sectorbourse.contracts.CanonicalByteArrayOutputStream;

/** 参与者上下文专用的受控二进制编解码基础设施。 */
final class ParticipantCanonicalBinaryV1 {
  private static final char[] BASE64 =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
  private static final int[] BASE64_VALUES = new int[128];

  static {
    Arrays.fill(BASE64_VALUES, -1);
    for (int index = 0; index < BASE64.length; index++) {
      BASE64_VALUES[BASE64[index]] = index;
    }
  }

  private ParticipantCanonicalBinaryV1() {}

  /** 当前格式的唯一写入器。 */
  static final class Writer {
    private final CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream(4_096);

    void writeInt(int value) {
      output.write(value >>> 24);
      output.write(value >>> 16);
      output.write(value >>> 8);
      output.write(value);
    }

    void writeLong(long value) {
      writeInt((int) (value >>> 32));
      writeInt((int) value);
    }

    void writeBoolean(boolean value) {
      output.write(value ? 1 : 0);
    }

    void writeUTF(String value) {
      if (value == null) {
        throw new NullPointerException("value");
      }
      int encodedLength = modifiedUtf8Length(value);
      if (encodedLength > 65_535) {
        throw new IllegalArgumentException("participant UTF value is too long");
      }
      output.write(encodedLength >>> 8);
      output.write(encodedLength);
      for (int index = 0; index < value.length(); index++) {
        int codeUnit = value.charAt(index);
        if (codeUnit >= 0x0001 && codeUnit <= 0x007f) {
          output.write(codeUnit);
        } else if (codeUnit <= 0x07ff) {
          output.write(0xc0 | ((codeUnit >> 6) & 0x1f));
          output.write(0x80 | (codeUnit & 0x3f));
        } else {
          output.write(0xe0 | ((codeUnit >> 12) & 0x0f));
          output.write(0x80 | ((codeUnit >> 6) & 0x3f));
          output.write(0x80 | (codeUnit & 0x3f));
        }
      }
    }

    String toBase64() {
      return encodeBase64(output.toByteArray());
    }
  }

  /** 当前格式的唯一读取器。 */
  static final class Reader {
    private final byte[] input;
    private int offset;

    private Reader(byte[] input) {
      this.input = input;
    }

    static Reader fromBase64(String source) {
      return new Reader(decodeBase64(source));
    }

    int readInt() {
      require(4);
      int value =
          ((input[offset] & 0xff) << 24)
              | ((input[offset + 1] & 0xff) << 16)
              | ((input[offset + 2] & 0xff) << 8)
              | (input[offset + 3] & 0xff);
      offset += 4;
      return value;
    }

    long readLong() {
      long high = readInt() & 0xffff_ffffL;
      long low = readInt() & 0xffff_ffffL;
      return (high << 32) | low;
    }

    boolean readBoolean() {
      require(1);
      return input[offset++] != 0;
    }

    String readUTF() {
      require(2);
      int length = ((input[offset] & 0xff) << 8) | (input[offset + 1] & 0xff);
      offset += 2;
      require(length);
      StringBuilder value = new StringBuilder(length);
      int end = offset + length;
      while (offset < end) {
        int first = input[offset++] & 0xff;
        if (first >= 0x01 && first <= 0x7f) {
          value.append((char) first);
        } else if ((first & 0xe0) == 0xc0) {
          int second = continuation(end);
          char decoded = (char) (((first & 0x1f) << 6) | second);
          if (decoded != 0 && decoded < 0x80) {
            throw new IllegalArgumentException("participant UTF encoding is overlong");
          }
          value.append(decoded);
        } else if ((first & 0xf0) == 0xe0) {
          int second = continuation(end);
          int third = continuation(end);
          char decoded = (char) (((first & 0x0f) << 12) | (second << 6) | third);
          if (decoded < 0x0800) {
            throw new IllegalArgumentException("participant UTF encoding is overlong");
          }
          value.append(decoded);
        } else {
          throw new IllegalArgumentException("participant UTF encoding is invalid");
        }
      }
      return value.toString();
    }

    int remaining() {
      return input.length - offset;
    }

    private int continuation(int end) {
      if (offset >= end) {
        throw new IllegalArgumentException("participant UTF encoding is truncated");
      }
      int value = input[offset++] & 0xff;
      if ((value & 0xc0) != 0x80) {
        throw new IllegalArgumentException("participant UTF continuation is invalid");
      }
      return value & 0x3f;
    }

    private void require(int count) {
      if (count < 0 || count > input.length - offset) {
        throw new IllegalArgumentException("participant context payload is truncated");
      }
    }
  }

  private static int modifiedUtf8Length(String value) {
    int length = 0;
    for (int index = 0; index < value.length(); index++) {
      int codeUnit = value.charAt(index);
      if (codeUnit >= 0x0001 && codeUnit <= 0x007f) {
        length++;
      } else if (codeUnit <= 0x07ff) {
        length += 2;
      } else {
        length += 3;
      }
    }
    return length;
  }

  private static String encodeBase64(byte[] source) {
    StringBuilder encoded = new StringBuilder(((source.length + 2) / 3) * 4);
    for (int index = 0; index < source.length; index += 3) {
      int first = source[index] & 0xff;
      int second = index + 1 < source.length ? source[index + 1] & 0xff : 0;
      int third = index + 2 < source.length ? source[index + 2] & 0xff : 0;
      encoded.append(BASE64[first >>> 2]);
      encoded.append(BASE64[((first & 0x03) << 4) | (second >>> 4)]);
      encoded.append(
          index + 1 < source.length ? BASE64[((second & 0x0f) << 2) | (third >>> 6)] : '=');
      encoded.append(index + 2 < source.length ? BASE64[third & 0x3f] : '=');
    }
    return encoded.toString();
  }

  private static byte[] decodeBase64(String source) {
    if (source == null || source.length() % 4 != 0) {
      throw new IllegalArgumentException("participant context Base64 length is invalid");
    }
    if (source.isEmpty()) {
      return new byte[0];
    }
    int padding = source.endsWith("==") ? 2 : source.endsWith("=") ? 1 : 0;
    int decodedLength = (source.length() / 4) * 3 - padding;
    byte[] decoded = new byte[decodedLength];
    int outputOffset = 0;
    for (int index = 0; index < source.length(); index += 4) {
      int first = base64Value(source.charAt(index));
      int second = base64Value(source.charAt(index + 1));
      char thirdCharacter = source.charAt(index + 2);
      char fourthCharacter = source.charAt(index + 3);
      boolean finalQuartet = index + 4 == source.length();
      boolean validPadding =
          finalQuartet
              && ((thirdCharacter == '=' && fourthCharacter == '=' && padding == 2)
                  || (thirdCharacter != '=' && fourthCharacter == '=' && padding == 1)
                  || (thirdCharacter != '=' && fourthCharacter != '=' && padding == 0));
      if ((thirdCharacter == '=' || fourthCharacter == '=') && !validPadding) {
        throw new IllegalArgumentException("participant context Base64 padding is invalid");
      }
      int third = thirdCharacter == '=' ? 0 : base64Value(thirdCharacter);
      int fourth = fourthCharacter == '=' ? 0 : base64Value(fourthCharacter);
      if (first < 0 || second < 0 || third < 0 || fourth < 0) {
        throw new IllegalArgumentException("participant context Base64 character is invalid");
      }
      int combined = (first << 18) | (second << 12) | (third << 6) | fourth;
      if (outputOffset < decodedLength) {
        decoded[outputOffset++] = (byte) (combined >>> 16);
      }
      if (outputOffset < decodedLength) {
        decoded[outputOffset++] = (byte) (combined >>> 8);
      }
      if (outputOffset < decodedLength) {
        decoded[outputOffset++] = (byte) combined;
      }
    }
    return decoded;
  }

  private static int base64Value(char value) {
    return value < BASE64_VALUES.length ? BASE64_VALUES[value] : -1;
  }
}
