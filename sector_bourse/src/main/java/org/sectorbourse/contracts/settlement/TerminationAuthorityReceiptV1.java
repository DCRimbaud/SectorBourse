// Rust 权威终止回执在核心边界上的不可变投影。
// 回执携带完整 canonical ledger transaction、经济金额和结算前后持仓版本证据，供宿主审计发布使用。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;

/**
 * 一次 Rust 权威股票终止的完整只读回执。
 *
 * <p>该对象不拥有账户、账本或持仓，只把 Rust 已提交事实转换为宿主可验证的 typed evidence。构造时重算全部经济闭合关系，避免 UI 或适配器传入局部拼装的成功结果。
 */
public final class TerminationAuthorityReceiptV1 {
  private final boolean replayed;
  private final String transactionId;
  private final String auditBatchIdentityHash;
  private final LedgerTransaction ledgerTransaction;
  private final long settledQuantity;
  private final Price referencePrice;
  private final Money grossNotional;
  private final Money explicitHaircut;
  private final Money grossCashflow;
  private final Money carryingAmount;
  private final Money terminationFee;
  private final Money netCashflow;
  private final Money cashIncrease;
  private final Money cashDecrease;
  private final Money debtIncrease;
  private final Money realizedPnl;
  private final long beforePositionVersion;
  private final String beforePositionHash;
  private final long afterPositionVersion;
  private final String afterPositionHash;

  /**
   * 创建一个经过经济闭合校验的 authority 回执。
   *
   * @param replayed Rust 是否返回精确重放
   * @param transactionId Rust 终止账本交易身份
   * @param auditBatchIdentityHash 跨语言共同使用的 audit 批次身份
   * @param ledgerTransaction Rust canonical 账本交易
   * @param settledQuantity 已结算数量
   * @param referencePrice 已认证参考价
   * @param grossNotional 未扣折价的名义金额
   * @param explicitHaircut 显式终止折价
   * @param grossCashflow 扣除折价后的毛现金流
   * @param carryingAmount 已结算持仓成本
   * @param terminationFee 终止费用
   * @param netCashflow 费用后的有符号净现金流
   * @param cashIncrease 自由现金增加
   * @param cashDecrease 自由现金减少
   * @param debtIncrease 债务增加
   * @param realizedPnl 已实现盈亏
   * @param beforePositionVersion 结算前持仓版本
   * @param beforePositionHash 结算前持仓哈希
   * @param afterPositionVersion 结算后持仓版本
   * @param afterPositionHash 结算后持仓哈希
   */
  public TerminationAuthorityReceiptV1(
      boolean replayed,
      String transactionId,
      String auditBatchIdentityHash,
      LedgerTransaction ledgerTransaction,
      long settledQuantity,
      Price referencePrice,
      Money grossNotional,
      Money explicitHaircut,
      Money grossCashflow,
      Money carryingAmount,
      Money terminationFee,
      Money netCashflow,
      Money cashIncrease,
      Money cashDecrease,
      Money debtIncrease,
      Money realizedPnl,
      long beforePositionVersion,
      String beforePositionHash,
      long afterPositionVersion,
      String afterPositionHash) {
    this.replayed = replayed;
    this.transactionId = SettlementText.requireIdentifier(transactionId, "transactionId", 128);
    this.auditBatchIdentityHash =
        SettlementText.requireSha256(auditBatchIdentityHash, "auditBatchIdentityHash");
    this.ledgerTransaction = Objects.requireNonNull(ledgerTransaction, "ledgerTransaction").copy();
    if (settledQuantity <= 0L) {
      throw new IllegalArgumentException("settledQuantity must be positive");
    }
    this.settledQuantity = settledQuantity;
    this.referencePrice = Objects.requireNonNull(referencePrice, "referencePrice");
    this.grossNotional = Objects.requireNonNull(grossNotional, "grossNotional");
    this.explicitHaircut = Objects.requireNonNull(explicitHaircut, "explicitHaircut");
    this.grossCashflow = Objects.requireNonNull(grossCashflow, "grossCashflow");
    this.carryingAmount = Objects.requireNonNull(carryingAmount, "carryingAmount");
    this.terminationFee = Objects.requireNonNull(terminationFee, "terminationFee");
    this.netCashflow = Objects.requireNonNull(netCashflow, "netCashflow");
    this.cashIncrease = Objects.requireNonNull(cashIncrease, "cashIncrease");
    this.cashDecrease = Objects.requireNonNull(cashDecrease, "cashDecrease");
    this.debtIncrease = Objects.requireNonNull(debtIncrease, "debtIncrease");
    this.realizedPnl = Objects.requireNonNull(realizedPnl, "realizedPnl");
    if (beforePositionVersion <= 0L) {
      throw new IllegalArgumentException("beforePositionVersion must be positive");
    }
    if (afterPositionVersion != Math.addExact(beforePositionVersion, 1L)) {
      throw new IllegalArgumentException("position versions must advance exactly once");
    }
    this.beforePositionVersion = beforePositionVersion;
    this.beforePositionHash =
        SettlementText.requireSha256(beforePositionHash, "beforePositionHash");
    this.afterPositionVersion = afterPositionVersion;
    this.afterPositionHash = SettlementText.requireSha256(afterPositionHash, "afterPositionHash");
    validateEconomics();
    validateLedgerIdentity();
  }

  /** 返回 Rust 是否精确重放了既有终止交易。 */
  public boolean replayed() {
    return replayed;
  }

  /** 返回 Rust 终止账本交易身份。 */
  public String transactionId() {
    return transactionId;
  }

  /** 返回跨语言共同使用的 audit 批次身份。 */
  public String auditBatchIdentityHash() {
    return auditBatchIdentityHash;
  }

  /** 返回 Rust canonical 账本交易的防御性副本。 */
  public LedgerTransaction ledgerTransaction() {
    return ledgerTransaction.copy();
  }

  /** 返回已结算数量。 */
  public long settledQuantity() {
    return settledQuantity;
  }

  /** 返回已认证参考价。 */
  public Price referencePrice() {
    return referencePrice;
  }

  /** 返回未扣折价的名义金额。 */
  public Money grossNotional() {
    return grossNotional;
  }

  /** 返回显式终止折价。 */
  public Money explicitHaircut() {
    return explicitHaircut;
  }

  /** 返回扣除折价后的毛现金流。 */
  public Money grossCashflow() {
    return grossCashflow;
  }

  /** 返回已结算持仓成本。 */
  public Money carryingAmount() {
    return carryingAmount;
  }

  /** 返回终止费用。 */
  public Money terminationFee() {
    return terminationFee;
  }

  /** 返回费用后的有符号净现金流。 */
  public Money netCashflow() {
    return netCashflow;
  }

  /** 返回自由现金增加。 */
  public Money cashIncrease() {
    return cashIncrease;
  }

  /** 返回自由现金减少。 */
  public Money cashDecrease() {
    return cashDecrease;
  }

  /** 返回债务增加。 */
  public Money debtIncrease() {
    return debtIncrease;
  }

  /** 返回已实现盈亏。 */
  public Money realizedPnl() {
    return realizedPnl;
  }

  /** 返回结算前持仓版本。 */
  public long beforePositionVersion() {
    return beforePositionVersion;
  }

  /** 返回结算前持仓哈希。 */
  public String beforePositionHash() {
    return beforePositionHash;
  }

  /** 返回结算后持仓版本。 */
  public long afterPositionVersion() {
    return afterPositionVersion;
  }

  /** 返回结算后持仓哈希。 */
  public String afterPositionHash() {
    return afterPositionHash;
  }

  private void validateEconomics() {
    if (!referencePrice.equals(Price.ofRaw(referencePrice.raw())) || referencePrice.raw() <= 0L) {
      throw new IllegalArgumentException("referencePrice must be positive");
    }
    if (grossNotional.isNegative()
        || explicitHaircut.isNegative()
        || grossCashflow.isNegative()
        || carryingAmount.isNegative()
        || terminationFee.isNegative()
        || cashIncrease.isNegative()
        || cashDecrease.isNegative()
        || debtIncrease.isNegative()) {
      throw new IllegalArgumentException("termination receipt amounts must be non-negative");
    }
    if (Math.multiplyExact(settledQuantity, referencePrice.raw()) != grossNotional.minorUnits()
        || !grossNotional.minus(explicitHaircut).equals(grossCashflow)
        || !grossNotional.isPositive()
        || !grossCashflow.isPositive()
        || !grossCashflow.minus(terminationFee).equals(netCashflow)
        || !grossCashflow.minus(carryingAmount).equals(realizedPnl)) {
      throw new IllegalArgumentException("termination receipt economics do not close");
    }
    Money obligation = netCashflow.isNegative() ? netCashflow.negated() : Money.zero();
    if (!cashIncrease.equals(netCashflow.isPositive() ? netCashflow : Money.zero())
        || !cashDecrease.plus(debtIncrease).equals(obligation)
        || (cashIncrease.isPositive() && (!cashDecrease.isZero() || !debtIncrease.isZero()))) {
      throw new IllegalArgumentException("termination receipt cash waterfall does not close");
    }
  }

  private void validateLedgerIdentity() {
    if (!ledgerTransaction.transactionId().equals(transactionId)
        || !ledgerTransaction
            .terminationBatchIdentityHash()
            .orElse("")
            .equals(auditBatchIdentityHash)
        || ledgerTransaction.settlementCashflowVersion().orElse(0) != 1
        || !transactionId.equals("term-tx-" + auditBatchIdentityHash)
        || !ledgerTransaction
            .sourceEventId()
            .orElse("")
            .equals("term-receipt-" + auditBatchIdentityHash)) {
      throw new IllegalArgumentException("termination receipt ledger identity does not close");
    }
  }
}
