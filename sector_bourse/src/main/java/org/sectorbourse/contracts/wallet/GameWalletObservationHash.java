// 游戏钱包观测的规范 SHA-256 编码器：按固定域分隔前缀与标签化字段顺序序列化后摘要。
// 不变量：编码含模式版本、状态、原始文本与浮点往返标志、最小货币单位、钱包量子与游戏日期，可选字段以存在位区分缺失与零。
// 序列化：文本为 UTF-8 长度前缀，整数为大端序，输出为 64 位小写十六进制，任何字段顺序或格式变更都会改变哈希。
// 失败语义：输入为 null 抛出 NullPointerException，SHA-256 不可用抛出 IllegalStateException。
// 边界：包私有纯函数，无状态无副作用，禁止在编码中引入环境相关数据。

package org.sectorbourse.contracts.wallet;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;

/** {@link GameWalletObservation} 的规范 SHA-256 编码器。 */
final class GameWalletObservationHash {
  private static final String DOMAIN = "SXB_GAME_WALLET_OBSERVATION_V1";
  private static final char[] LOWER_HEX = "0123456789abcdef".toCharArray();

  /** 防止实例化。 */
  private GameWalletObservationHash() {}

  static String hash(GameWalletObservation value) {
    Objects.requireNonNull(value, "value");
    Writer writer = new Writer(DOMAIN);
    writer.unsignedInt("schemaVersion", 1);
    writer.text("status", value.status().name());
    writer.text("issue", value.issue().name());
    writer.optionalText("rawCreditsText", value.rawCreditsText());
    writer.optionalInt("rawCreditsBits", value.rawCreditsBits());
    writer.bool("rawFloatRoundTripsExactly", value.rawFloatRoundTripsExactly());
    writer.optionalLong("minorUnits", value.minorUnits());
    writer.signedLong("walletQuantum", value.walletQuantum());
    writer.optionalLong("gameDay", value.gameDay());
    writer.text("gameDate", value.gameDate());
    return writer.finish();
  }

  private static final class Writer {
    private byte[] bytes = new byte[128];
    private int size;

    private Writer(String domain) {
      text(domain);
    }

    private void text(String tag, String value) {
      text(tag);
      text(value);
    }

    private void optionalText(String tag, java.util.Optional<String> value) {
      text(tag);
      bool(value.isPresent());
      if (value.isPresent()) {
        text(value.get());
      }
    }

    private void optionalInt(String tag, java.util.OptionalInt value) {
      text(tag);
      bool(value.isPresent());
      if (value.isPresent()) {
        writeInt(value.getAsInt());
      }
    }

    private void optionalLong(String tag, java.util.OptionalLong value) {
      text(tag);
      bool(value.isPresent());
      if (value.isPresent()) {
        writeLong(value.getAsLong());
      }
    }

    private void unsignedInt(String tag, int value) {
      text(tag);
      writeInt(value);
    }

    private void signedLong(String tag, long value) {
      text(tag);
      writeLong(value);
    }

    private void bool(String tag, boolean value) {
      text(tag);
      bool(value);
    }

    private void bool(boolean value) {
      writeByte(value ? 1 : 0);
    }

    private void text(String value) {
      byte[] encoded = Objects.requireNonNull(value, "text").getBytes(StandardCharsets.UTF_8);
      writeInt(encoded.length);
      writeBytes(encoded);
    }

    private void writeInt(int value) {
      writeByte((value >>> 24) & 0xff);
      writeByte((value >>> 16) & 0xff);
      writeByte((value >>> 8) & 0xff);
      writeByte(value & 0xff);
    }

    private void writeLong(long value) {
      writeByte((int) (value >>> 56) & 0xff);
      writeByte((int) (value >>> 48) & 0xff);
      writeByte((int) (value >>> 40) & 0xff);
      writeByte((int) (value >>> 32) & 0xff);
      writeByte((int) (value >>> 24) & 0xff);
      writeByte((int) (value >>> 16) & 0xff);
      writeByte((int) (value >>> 8) & 0xff);
      writeByte((int) value & 0xff);
    }

    private void writeByte(int value) {
      ensureCapacity(size + 1);
      bytes[size++] = (byte) value;
    }

    private void writeBytes(byte[] value) {
      ensureCapacity(size + value.length);
      System.arraycopy(value, 0, bytes, size, value.length);
      size += value.length;
    }

    private void ensureCapacity(int required) {
      if (required <= bytes.length) {
        return;
      }
      int capacity = bytes.length;
      while (capacity < required) {
        capacity = capacity << 1;
      }
      byte[] expanded = new byte[capacity];
      System.arraycopy(bytes, 0, expanded, 0, size);
      bytes = expanded;
    }

    private String finish() {
      try {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] content = new byte[size];
        System.arraycopy(bytes, 0, content, 0, size);
        return lowerHex(digest.digest(content));
      } catch (NoSuchAlgorithmException exception) {
        throw new IllegalStateException("SHA-256 is unavailable", exception);
      }
    }
  }

  private static String lowerHex(byte[] bytes) {
    char[] result = new char[bytes.length * 2];
    int cursor = 0;
    for (byte value : bytes) {
      int unsigned = value & 0xff;
      result[cursor++] = LOWER_HEX[unsigned >>> 4];
      result[cursor++] = LOWER_HEX[unsigned & 0x0f];
    }
    return String.valueOf(result);
  }
}
