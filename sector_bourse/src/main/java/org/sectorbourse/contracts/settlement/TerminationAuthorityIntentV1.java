// 冻结一次 Rust 权威终止所需的经济条款与宿主审计身份。
// 该值由终止域在共享变更屏障内构造，调用方不得自行拼接或替换 audit identity。

package org.sectorbourse.contracts.settlement;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** Rust 权威终止命令与宿主审计批次身份的不可变绑定。 */
public final class TerminationAuthorityIntentV1 {
  private final TerminationSettlementCommandV1 command;
  private final String auditBatchIdentityHash;
  private final Price referencePrice;
  private final RatePpm feeRate;
  private final Money fixedFee;
  private final RateBps explicitHaircut;

  /**
   * 创建一个完整的 authority 终止意图。
   *
   * @param command 已冻结的终止命令
   * @param auditBatchIdentityHash Java plan/record/quote 派生的小写 SHA-256
   * @param referencePrice 已认证终止参考价
   * @param feeRate 比例终止费用率
   * @param fixedFee 固定终止费用
   * @param explicitHaircut 显式终止折价
   */
  public TerminationAuthorityIntentV1(
      TerminationSettlementCommandV1 command,
      String auditBatchIdentityHash,
      Price referencePrice,
      RatePpm feeRate,
      Money fixedFee,
      RateBps explicitHaircut) {
    this.command = Objects.requireNonNull(command, "command");
    this.auditBatchIdentityHash =
        SettlementText.requireSha256(auditBatchIdentityHash, "auditBatchIdentityHash");
    this.referencePrice = Objects.requireNonNull(referencePrice, "referencePrice");
    this.feeRate = Objects.requireNonNull(feeRate, "feeRate");
    this.fixedFee = Objects.requireNonNull(fixedFee, "fixedFee");
    this.explicitHaircut = Objects.requireNonNull(explicitHaircut, "explicitHaircut");
    if (feeRate.ppm() < 0L || fixedFee.isNegative() || explicitHaircut.minorUnits() < 0L) {
      throw new IllegalArgumentException("termination authority economics must be non-negative");
    }
    if (!SettlementHashV1.recomputeSettlementCommandHash(command).equals(command.commandHash())) {
      throw new IllegalArgumentException("termination authority command hash is invalid");
    }
  }

  /** 返回已冻结的终止命令。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "TerminationSettlementCommandV1 is an immutable value object.")
  public TerminationSettlementCommandV1 command() {
    return command;
  }

  /** 返回 Java audit 批次身份。 */
  public String auditBatchIdentityHash() {
    return auditBatchIdentityHash;
  }

  /** 返回已认证终止参考价。 */
  public Price referencePrice() {
    return referencePrice;
  }

  /** 返回比例终止费用率。 */
  public RatePpm feeRate() {
    return feeRate;
  }

  /** 返回固定终止费用。 */
  public Money fixedFee() {
    return fixedFee;
  }

  /** 返回显式终止折价。 */
  public RateBps explicitHaircut() {
    return explicitHaircut;
  }
}
