/*
 * 文件职责：为公开信号和批次提供独立哈希复算入口，供恢复和测试验证。
 * 边界：只复算 canonical 哈希，不读取游戏、不修改对象。
 */
package org.sectorbourse.contracts.participant;

import java.util.Objects;

/** 公开市场信号的规范哈希复算器。 */
public final class PublicMarketSignalHashVerifier {
  private PublicMarketSignalHashVerifier() {}

  public static String recomputeSignalHash(PublicMarketSignalV1 value) {
    return CanonicalParticipantHash.publicSignal(Objects.requireNonNull(value, "value"));
  }

  public static String recomputeBatchHash(PublicMarketSignalBatchV1 value) {
    return CanonicalParticipantHash.publicSignalBatch(Objects.requireNonNull(value, "value"));
  }

  public static String assignmentId(String batchHash, String instrumentId, long dayId, long tick) {
    return "public-"
        + CanonicalParticipantHash.publicAssignment(
                Objects.requireNonNull(batchHash, "batchHash"),
                Objects.requireNonNull(instrumentId, "instrumentId"),
                dayId,
                tick)
            .substring(0, 32);
  }
}
