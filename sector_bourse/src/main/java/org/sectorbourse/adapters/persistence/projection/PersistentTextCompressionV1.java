/*
 * 职责：为游戏 persistent-data 和 v3 紧凑载荷提供脚本 ClassLoader 可执行的确定性文本压缩。
 * 格式：新写入使用纯 Java LZ + 自定义 Base64 的 SXBL1；旧 SXBZ1 Deflate 文本继续只读兼容。
 * 边界：只压缩/还原文本本身，不解释业务 JSON，不改变 canonical 哈希或根结构。
 * 失败语义：前缀、Base64、LZ token、UTF-8 或安全上限非法时 fail closed，不返回半解压文本。
 * 最近修改：2026-12-19。
 */
package org.sectorbourse.adapters.persistence.projection;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** persistent-data generation domain 的脚本安全确定性文本编码。 */
public final class PersistentTextCompressionV1 {
  /** 新物理压缩文本的稳定前缀。 */
  public static final String PREFIX = "SXBL1:";

  /** 旧版 Deflate 文本的只读前缀。 */
  public static final String LEGACY_PREFIX = "SXBZ1:";

  /** v3 外层 payload_codec 使用的新稳定标识。 */
  public static final String CODEC_ID = "SXBL1";

  /** 旧 v3 外层 payload_codec 标识，仅供已有存档只读兼容。 */
  public static final String LEGACY_CODEC_ID = "SXBZ1";

  /** 小于该长度的文本保持明文，避免压缩头和 Base64 膨胀。 */
  public static final int MIN_COMPRESS_CHARS = 1024;

  /** 单段解压上限，防止损坏存档造成无界分配。 */
  public static final int MAX_DECOMPRESSED_BYTES = 128 * 1024 * 1024;

  private static final int HASH_SIZE = 1 << 15;
  private static final int HASH_MASK = HASH_SIZE - 1;
  private static final int WINDOW_SIZE = 1 << 16;
  private static final int WINDOW_MASK = WINDOW_SIZE - 1;
  private static final int MIN_MATCH = 4;
  private static final int MAX_MATCH = 130;
  private static final int MAX_CHAIN = 64;
  private static final char[] BASE64 =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

  private PersistentTextCompressionV1() {}

  /**
   * 返回适合写入物理 map 的文本；压缩不划算时原样返回。
   *
   * @param canonicalText immutable canonical 域文本
   * @return 明文或带版本的脚本安全压缩文本
   */
  public static String encodeIfBeneficial(String canonicalText) {
    Objects.requireNonNull(canonicalText, "canonicalText");
    if (canonicalText.length() < MIN_COMPRESS_CHARS || isCompressed(canonicalText)) {
      return canonicalText;
    }
    byte[] source = canonicalText.getBytes(StandardCharsets.UTF_8);
    String encoded = PREFIX + encodeBase64(compress(source));
    return encoded.length() + 16 < canonicalText.length() ? encoded : canonicalText;
  }

  /**
   * 还原物理文本；明文原样返回。
   *
   * @param storedText 物理 map 中的文本
   * @return 原始 canonical 文本
   */
  public static String decode(String storedText) {
    Objects.requireNonNull(storedText, "storedText");
    if (storedText.startsWith(LEGACY_PREFIX)) {
      return decodeLegacyDeflate(storedText);
    }
    if (!storedText.startsWith(PREFIX)) {
      return storedText;
    }
    try {
      byte[] compressed = decodeBase64(storedText.substring(PREFIX.length()));
      byte[] inflated = decompress(compressed);
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(inflated))
          .toString();
    } catch (IllegalArgumentException | CharacterCodingException failure) {
      throw new IllegalArgumentException("persistent text compression is invalid", failure);
    }
  }

  /** 判断文本是否使用任一受支持的压缩前缀。 */
  public static boolean isCompressed(String text) {
    Objects.requireNonNull(text, "text");
    return text.startsWith(PREFIX) || text.startsWith(LEGACY_PREFIX);
  }

  /** 返回压缩文本对应的稳定 codec 标识；明文不接受。 */
  public static String codecId(String storedText) {
    Objects.requireNonNull(storedText, "storedText");
    if (storedText.startsWith(PREFIX)) {
      return CODEC_ID;
    }
    if (storedText.startsWith(LEGACY_PREFIX)) {
      return LEGACY_CODEC_ID;
    }
    throw new IllegalArgumentException("persistent text compression prefix is invalid");
  }

  /** 返回文本写入物理 map 后的 Java char 数。 */
  public static int storedJavaChars(String canonicalText) {
    return encodeIfBeneficial(canonicalText).length();
  }

  private static byte[] compress(byte[] source) {
    if (source.length == 0) {
      return new byte[0];
    }
    int[] head = new int[HASH_SIZE];
    int[] previous = new int[WINDOW_SIZE];
    fill(head, -1);
    fill(previous, -1);
    ByteSink output = new ByteSink(Math.max(64, source.length / 3));
    int literalStart = 0;
    int position = 0;
    while (position < source.length) {
      int bestLength = 0;
      int bestDistance = 0;
      int maximum = Math.min(MAX_MATCH, source.length - position);
      if (maximum >= MIN_MATCH) {
        int hash = hash(source, position);
        int candidate = head[hash];
        int chain = 0;
        while (candidate >= 0 && position - candidate <= WINDOW_SIZE && chain < MAX_CHAIN) {
          if (bestLength < maximum
              && source[candidate + bestLength] == source[position + bestLength]) {
            int length = 0;
            while (length < maximum && source[candidate + length] == source[position + length]) {
              length++;
            }
            if (length > bestLength) {
              bestLength = length;
              bestDistance = position - candidate;
              if (bestLength == maximum) {
                break;
              }
            }
          }
          int next = previous[candidate & WINDOW_MASK];
          if (next >= candidate) {
            break;
          }
          candidate = next;
          chain++;
        }
      }
      insert(source, position, head, previous);
      if (bestLength >= MIN_MATCH) {
        appendLiterals(output, source, literalStart, position);
        output.write(0x80 | (bestLength - MIN_MATCH));
        int distanceMinusOne = bestDistance - 1;
        output.write(distanceMinusOne & 0xff);
        output.write((distanceMinusOne >>> 8) & 0xff);
        for (int index = 1; index < bestLength; index++) {
          insert(source, position + index, head, previous);
        }
        position += bestLength;
        literalStart = position;
      } else {
        position++;
      }
    }
    appendLiterals(output, source, literalStart, source.length);
    return output.toByteArray();
  }

  private static byte[] decompress(byte[] source) {
    ByteSink output = new ByteSink(Math.max(64, source.length * 3));
    int position = 0;
    while (position < source.length) {
      int control = source[position++] & 0xff;
      if (control < 0x80) {
        int length = control + 1;
        if (position + length > source.length) {
          throw new IllegalArgumentException("literal token ended before its payload");
        }
        output.write(source, position, length);
        position += length;
        continue;
      }
      int length = (control & 0x7f) + MIN_MATCH;
      if (position + 2 > source.length) {
        throw new IllegalArgumentException("match token is missing its distance");
      }
      int distanceMinusOne = (source[position] & 0xff) | ((source[position + 1] & 0xff) << 8);
      position += 2;
      int distance = distanceMinusOne + 1;
      if (distance > output.size()) {
        throw new IllegalArgumentException("match distance exceeds decoded output");
      }
      output.copyMatch(distance, length);
    }
    return output.toByteArray();
  }

  private static void insert(byte[] source, int position, int[] head, int[] previous) {
    if (position < 0 || position + MIN_MATCH > source.length) {
      return;
    }
    int hash = hash(source, position);
    previous[position & WINDOW_MASK] = head[hash];
    head[hash] = position;
  }

  private static int hash(byte[] source, int position) {
    int value =
        ((source[position] & 0xff) << 24)
            | ((source[position + 1] & 0xff) << 16)
            | ((source[position + 2] & 0xff) << 8)
            | (source[position + 3] & 0xff);
    value ^= value >>> 16;
    return (value * 0x7feb352d) >>> 17 & HASH_MASK;
  }

  private static void appendLiterals(ByteSink output, byte[] source, int start, int end) {
    int position = start;
    while (position < end) {
      int length = Math.min(128, end - position);
      output.write(length - 1);
      output.write(source, position, length);
      position += length;
    }
  }

  private static void fill(int[] values, int value) {
    for (int index = 0; index < values.length; index++) {
      values[index] = value;
    }
  }

  private static String encodeBase64(byte[] source) {
    StringBuilder result = new StringBuilder((source.length + 2) / 3 * 4);
    int position = 0;
    while (position + 3 <= source.length) {
      int first = source[position++] & 0xff;
      int second = source[position++] & 0xff;
      int third = source[position++] & 0xff;
      result.append(BASE64[first >>> 2]);
      result.append(BASE64[(first << 4 | second >>> 4) & 0x3f]);
      result.append(BASE64[(second << 2 | third >>> 6) & 0x3f]);
      result.append(BASE64[third & 0x3f]);
    }
    int remaining = source.length - position;
    if (remaining == 1) {
      int first = source[position] & 0xff;
      result.append(BASE64[first >>> 2]);
      result.append(BASE64[(first << 4) & 0x3f]);
      result.append("==");
    } else if (remaining == 2) {
      int first = source[position] & 0xff;
      int second = source[position + 1] & 0xff;
      result.append(BASE64[first >>> 2]);
      result.append(BASE64[(first << 4 | second >>> 4) & 0x3f]);
      result.append(BASE64[(second << 2) & 0x3f]);
      result.append('=');
    }
    return result.toString();
  }

  private static byte[] decodeBase64(String source) {
    if (source.isEmpty() || (source.length() & 3) != 0) {
      throw new IllegalArgumentException("compressed text Base64 length is invalid");
    }
    ByteSink output = new ByteSink(source.length() / 4 * 3);
    for (int position = 0; position < source.length(); position += 4) {
      boolean last = position + 4 == source.length();
      char first = source.charAt(position);
      char second = source.charAt(position + 1);
      char third = source.charAt(position + 2);
      char fourth = source.charAt(position + 3);
      int firstValue = base64Value(first);
      int secondValue = base64Value(second);
      if (third == '=') {
        if (!last || fourth != '=' || (secondValue & 0x0f) != 0) {
          throw new IllegalArgumentException("compressed text Base64 padding is invalid");
        }
        output.write(firstValue << 2 | secondValue >>> 4);
        continue;
      }
      int thirdValue = base64Value(third);
      output.write(firstValue << 2 | secondValue >>> 4);
      output.write((secondValue << 4 | thirdValue >>> 2) & 0xff);
      if (fourth == '=') {
        if (!last || (thirdValue & 0x03) != 0) {
          throw new IllegalArgumentException("compressed text Base64 padding is invalid");
        }
        continue;
      }
      int fourthValue = base64Value(fourth);
      output.write((thirdValue << 6 | fourthValue) & 0xff);
    }
    return output.toByteArray();
  }

  private static int base64Value(char value) {
    if (value >= 'A' && value <= 'Z') {
      return value - 'A';
    }
    if (value >= 'a' && value <= 'z') {
      return value - 'a' + 26;
    }
    if (value >= '0' && value <= '9') {
      return value - '0' + 52;
    }
    if (value == '+') {
      return 62;
    }
    if (value == '/') {
      return 63;
    }
    throw new IllegalArgumentException("compressed text Base64 character is invalid");
  }

  private static String decodeLegacyDeflate(String storedText) {
    try {
      byte[] compressed = Base64.getDecoder().decode(storedText.substring(LEGACY_PREFIX.length()));
      byte[] inflated = inflateLegacyDeflate(compressed);
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(inflated))
          .toString();
    } catch (IllegalArgumentException | CharacterCodingException failure) {
      throw new IllegalArgumentException("legacy persistent text compression is invalid", failure);
    } catch (SecurityException failure) {
      throw new IllegalArgumentException(
          "legacy persistent text compression is blocked by the script classloader", failure);
    }
  }

  private static byte[] inflateLegacyDeflate(byte[] source) {
    Inflater inflater = new Inflater(true);
    try {
      inflater.setInput(source);
      ByteSink output = new ByteSink(Math.max(64, source.length * 3));
      byte[] buffer = new byte[8192];
      while (!inflater.finished()) {
        int written = inflater.inflate(buffer);
        if (written == 0) {
          if (inflater.needsDictionary() || inflater.needsInput()) {
            throw new IllegalArgumentException("compressed text ended before the Deflate stream");
          }
          throw new IllegalArgumentException("compressed text Deflate stream made no progress");
        }
        output.write(buffer, 0, written);
      }
      if (inflater.getRemaining() != 0) {
        throw new IllegalArgumentException("compressed text has trailing bytes");
      }
      return output.toByteArray();
    } catch (DataFormatException failure) {
      throw new IllegalArgumentException("compressed text is not a valid Deflate stream", failure);
    } finally {
      inflater.end();
    }
  }

  private static final class ByteSink {
    private byte[] bytes;
    private int size;

    private ByteSink(int initialCapacity) {
      bytes = new byte[Math.max(1, Math.min(initialCapacity, MAX_DECOMPRESSED_BYTES))];
    }

    private int size() {
      return size;
    }

    private void write(int value) {
      ensureCapacity(1);
      bytes[size++] = (byte) value;
    }

    private void write(byte[] source, int offset, int length) {
      ensureCapacity(length);
      System.arraycopy(source, offset, bytes, size, length);
      size += length;
    }

    private void copyMatch(int distance, int length) {
      ensureCapacity(length);
      for (int index = 0; index < length; index++) {
        bytes[size] = bytes[size - distance];
        size++;
      }
    }

    private byte[] toByteArray() {
      byte[] result = new byte[size];
      System.arraycopy(bytes, 0, result, 0, size);
      return result;
    }

    private void ensureCapacity(int additional) {
      if (additional < 0 || size > MAX_DECOMPRESSED_BYTES - additional) {
        throw new IllegalArgumentException("decompressed text exceeds the safety limit");
      }
      int required = size + additional;
      if (required <= bytes.length) {
        return;
      }
      int capacity = bytes.length;
      while (capacity < required) {
        int next = capacity << 1;
        if (next <= capacity || next > MAX_DECOMPRESSED_BYTES) {
          capacity = MAX_DECOMPRESSED_BYTES;
          break;
        }
        capacity = next;
      }
      if (capacity < required) {
        throw new IllegalArgumentException("decompressed text exceeds the safety limit");
      }
      byte[] expanded = new byte[capacity];
      System.arraycopy(bytes, 0, expanded, 0, size);
      bytes = expanded;
    }
  }
}
