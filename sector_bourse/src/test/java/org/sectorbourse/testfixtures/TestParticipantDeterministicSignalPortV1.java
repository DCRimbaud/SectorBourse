/*
 * 职责：为纯 Java 参与者引擎测试提供已冻结的独立信号 oracle。
 * 边界：只存在于测试源码，不进入生产 JAR，也不读取游戏或存档。
 */
package org.sectorbourse.testfixtures;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** 测试专用的参与者确定性信号独立实现。 */
public final class TestParticipantDeterministicSignalPortV1 {
  /** 无状态测试单例。 */
  public static final TestParticipantDeterministicSignalPortV1 INSTANCE =
      new TestParticipantDeterministicSignalPortV1();

  private static final long SIGNAL_RANGE_PPM = 200_001L;
  private static final long SIGNAL_BIAS_PPM = 100_000L;

  private TestParticipantDeterministicSignalPortV1() {}

  public Channels channels(String policyHash, String instrumentId, long dayId, long tick) {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
    digest.update("PARTICIPANT_SIGNAL_V1".getBytes(StandardCharsets.UTF_8));
    digest.update((byte) 0);
    digest.update(policyHash.getBytes(StandardCharsets.UTF_8));
    digest.update((byte) 0);
    digest.update(instrumentId.getBytes(StandardCharsets.UTF_8));
    updateLong(digest, dayId);
    updateLong(digest, tick);
    byte[] value = digest.digest();
    return new Channels(signalFrom(value, 0), signalFrom(value, 7), signalFrom(value, 14));
  }

  static final class Channels {
    private final long retailNoisePpm;
    private final long institutionNoisePpm;
    private final long attentionNoisePpm;

    private Channels(long retailNoisePpm, long institutionNoisePpm, long attentionNoisePpm) {
      this.retailNoisePpm = retailNoisePpm;
      this.institutionNoisePpm = institutionNoisePpm;
      this.attentionNoisePpm = attentionNoisePpm;
    }

    long retailNoisePpm() {
      return retailNoisePpm;
    }

    long institutionNoisePpm() {
      return institutionNoisePpm;
    }

    long attentionNoisePpm() {
      return attentionNoisePpm;
    }
  }

  private static long signalFrom(byte[] value, int offset) {
    long unsigned = 0L;
    for (int index = 0; index < 7; index++) {
      unsigned = (unsigned << 8) | (value[offset + index] & 0xffL);
    }
    return unsigned % SIGNAL_RANGE_PPM - SIGNAL_BIAS_PPM;
  }

  private static void updateLong(MessageDigest digest, long value) {
    for (int shift = 56; shift >= 0; shift -= 8) {
      digest.update((byte) (value >>> shift));
    }
  }
}
