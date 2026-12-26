/*
 * 职责：保存下一市场日开盘计划所需的上一已提交 lane 身份与参与者上下文。
 * 边界：不包含账户、订单、风险、公司新闻或完整行情快照。
 * 失败语义：空白的 instrumentId 或 snapshotHash 在构造期拒绝。
 */
package org.sectorbourse.contracts.market;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;

/** 下一市场日原始开盘观察的最小 carry 输入。 */
public final class MarketDayOpenCarryV1 {
  private final String instrumentId;
  private final String snapshotHash;
  private final Optional<ParticipantMarketContextV1> participantContext;

  public MarketDayOpenCarryV1(
      String instrumentId,
      String snapshotHash,
      Optional<ParticipantMarketContextV1> participantContext) {
    this.instrumentId = requireText(instrumentId, "instrumentId");
    this.snapshotHash = requireText(snapshotHash, "snapshotHash");
    this.participantContext = Objects.requireNonNull(participantContext, "participantContext");
  }

  public String instrumentId() {
    return instrumentId;
  }

  public String snapshotHash() {
    return snapshotHash;
  }

  public Optional<ParticipantMarketContextV1> participantContext() {
    return participantContext;
  }

  private static String requireText(String value, String label) {
    String checked = Objects.requireNonNull(value, label).trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }
}
