/*
 * 文件职责：复算参与者市场上下文规范哈希，供快照恢复和测试验证。
 * 边界：只读取不可变值，不访问游戏、状态存储或市场预算。
 */
package org.sectorbourse.contracts.participant;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import org.sectorbourse.contracts.CanonicalByteArrayOutputStream;

/** 参与者市场上下文哈希复算器。 */
public final class ParticipantMarketContextHashVerifier {
  private ParticipantMarketContextHashVerifier() {}

  public static String recompute(ParticipantMarketContextV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream(256);
    writeAscii(output, "PARTICIPANT_MARKET_CONTEXT_V1");
    writeTag(output, "openInputHash");
    writeHash(output, value.openInput().inputHash());
    writeTag(output, "flowStateHash");
    writeHash(output, value.flowState().stateHash());
    writeTag(output, "flowPolicyHash");
    writeHash(output, value.flowPolicy().policyHash());
    writeTag(output, "conflictStateHash");
    writeHash(output, value.conflictState().stateHash());
    writeTag(output, "sourceSignalCount");
    writeUnsignedInt(output, value.sourceSignals().size());
    for (PublicMarketSignalV1 signal : value.sourceSignals()) {
      writeTag(output, "sourceSignalHash");
      writeHash(output, signal.sourceHash());
    }
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(output.toByteArray());
      StringBuilder hex = new StringBuilder(digest.length * 2);
      for (byte item : digest) {
        int unsigned = item & 0xff;
        hex.append(Character.forDigit(unsigned >>> 4, 16));
        hex.append(Character.forDigit(unsigned & 0x0f, 16));
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 is unavailable", failure);
    }
  }

  private static void writeTag(CanonicalByteArrayOutputStream output, String value) {
    writeAscii(output, value);
  }

  private static void writeAscii(CanonicalByteArrayOutputStream output, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
    writeUnsignedInt(output, bytes.length);
    output.write(bytes, 0, bytes.length);
  }

  private static void writeHash(CanonicalByteArrayOutputStream output, String value) {
    Objects.requireNonNull(value, "hash");
    if (value.length() != 64) {
      throw new IllegalArgumentException("hash must be 64 lower-case hexadecimal characters");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException("hash must be 64 lower-case hexadecimal characters");
      }
    }
    for (int index = 0; index < value.length(); index += 2) {
      int high = Character.digit(value.charAt(index), 16);
      int low = Character.digit(value.charAt(index + 1), 16);
      output.write((high << 4) | low);
    }
  }

  private static void writeUnsignedInt(CanonicalByteArrayOutputStream output, int value) {
    if (value < 0) {
      throw new IllegalArgumentException("canonical integer must be non-negative");
    }
    output.write((value >>> 24) & 0xff);
    output.write((value >>> 16) & 0xff);
    output.write((value >>> 8) & 0xff);
    output.write(value & 0xff);
  }
}
