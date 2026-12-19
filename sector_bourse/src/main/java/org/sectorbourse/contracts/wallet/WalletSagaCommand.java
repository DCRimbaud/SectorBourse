// 钱包 Saga 命令：冻结模式、金额、账户、时间和确定性动作身份。
// 同一幂等键必须映射到同一载荷；重放不得再次修改钱包或账本。
package org.sectorbourse.contracts.wallet;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 针对显式钱包充值或负债还款的不可变调用方命令。
 *
 * <p>该命令不包含钱包余额、账户欠款或预期入账后的值。这些值会在 任何钱包变更之前被观测并冻结到持久化意图中。
 */
public final class WalletSagaCommand {
  /** 稳定的钱包 saga 标识。 */
  private final String walletIntentId;

  /** 稳定的外部钱包账户标识。 */
  private final String accountId;

  /** 可选的显式还款命令标识。 */
  private final String repaymentIntentId;

  /** 严格为正的请求钱包扣款金额。 */
  private final Money requestedWalletDebit;

  /** 冻结到派生交易中的非负账本 tick。 */
  private final long ledgerTick;

  /** 显式的充值或先还债后放贷的还款模式。 */
  private final WalletSagaMode mode;

  /** 创建一个已校验的命令。 */
  private WalletSagaCommand(
      String walletIntentId,
      String accountId,
      String repaymentIntentId,
      Money requestedWalletDebit,
      long ledgerTick,
      WalletSagaMode mode) {
    this.walletIntentId =
        WalletContractText.requireIdentifier(walletIntentId, "walletIntentId", 64);
    this.accountId = WalletContractText.requireIdentifier(accountId, "accountId", 64);
    this.repaymentIntentId =
        WalletContractText.optionalIdentifier(repaymentIntentId, "repaymentIntentId", 64);
    this.requestedWalletDebit =
        Objects.requireNonNull(requestedWalletDebit, "requestedWalletDebit");
    if (!requestedWalletDebit.isPositive()) {
      throw new IllegalArgumentException("requestedWalletDebit must be strictly positive");
    }
    if (ledgerTick < 0L) {
      throw new IllegalArgumentException("ledgerTick must be non-negative");
    }
    this.ledgerTick = ledgerTick;
    this.mode = Objects.requireNonNull(mode, "mode");
    if (mode == WalletSagaMode.REPAY_LIABILITIES && this.repaymentIntentId == null) {
      throw new IllegalArgumentException("Repayment mode requires repaymentIntentId");
    }
  }

  /**
   * 创建一个不会自动偿还负债的普通充值命令。
   *
   * @param walletIntentId 稳定的钱包 saga 标识
   * @param accountId 稳定的外部钱包账户标识
   * @param requestedWalletDebit 严格为正的请求钱包扣款金额
   * @param ledgerTick 非负账本 tick
   * @return 不可变的充值命令
   */
  public static WalletSagaCommand deposit(
      String walletIntentId, String accountId, Money requestedWalletDebit, long ledgerTick) {
    return new WalletSagaCommand(
        walletIntentId, accountId, null, requestedWalletDebit, ledgerTick, WalletSagaMode.DEPOSIT);
  }

  /**
   * 创建一个普通的从交易所提现到钱包的命令。
   *
   * @param walletIntentId 稳定的钱包 saga 标识
   * @param accountId 稳定的外部钱包账户标识
   * @param requestedWalletAmount 严格为正的请求钱包入账金额
   * @param ledgerTick 非负账本 tick
   * @return 不可变的提现命令
   */
  public static WalletSagaCommand withdraw(
      String walletIntentId, String accountId, Money requestedWalletAmount, long ledgerTick) {
    return new WalletSagaCommand(
        walletIntentId,
        accountId,
        null,
        requestedWalletAmount,
        ledgerTick,
        WalletSagaMode.WITHDRAW);
  }

  /**
   * 创建一个显式的先还债后放贷的还款命令。
   *
   * @param walletIntentId 稳定的钱包 saga 标识
   * @param accountId 稳定的外部钱包账户标识
   * @param repaymentIntentId 显式的用户还款命令标识
   * @param requestedWalletDebit 严格为正的请求钱包扣款金额
   * @param ledgerTick 非负账本 tick
   * @return 不可变的还款命令
   */
  public static WalletSagaCommand repayLiabilities(
      String walletIntentId,
      String accountId,
      String repaymentIntentId,
      Money requestedWalletDebit,
      long ledgerTick) {
    return new WalletSagaCommand(
        walletIntentId,
        accountId,
        repaymentIntentId,
        requestedWalletDebit,
        ledgerTick,
        WalletSagaMode.REPAY_LIABILITIES);
  }

  /**
   * 返回稳定的钱包 saga 标识。
   *
   * @return 可见 ASCII 的钱包意图标识
   */
  public String walletIntentId() {
    return walletIntentId;
  }

  /**
   * 返回稳定的外部钱包账户标识。
   *
   * @return 可见 ASCII 的账户标识
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回可选的显式还款命令标识。
   *
   * @return 可选的可见 ASCII 还款标识
   */
  public Optional<String> repaymentIntentId() {
    return Optional.ofNullable(repaymentIntentId);
  }

  /**
   * 返回原始的显式钱包扣款请求。
   *
   * @return 严格为正的请求金额
   */
  public Money requestedWalletDebit() {
    return requestedWalletDebit;
  }

  /**
   * 返回首次准备新意图时使用的账本 tick。
   *
   * @return 非负 tick
   */
  public long ledgerTick() {
    return ledgerTick;
  }

  /**
   * 返回显式的 saga 模式。
   *
   * @return 充值或还款模式
   */
  public WalletSagaMode mode() {
    return mode;
  }

  /**
   * 测试此命令是否与现有意图是同一逻辑请求。
   *
   * <p>账本 tick 被有意排除在外，以便后续重试可以继续沿用最初 冻结的 tick。
   *
   * @param intent 现有的持久化意图
   * @return 当业务标识、金额、模式和账户均匹配时返回 {@code true}
   * @throws NullPointerException 当 {@code intent} 为 {@code null} 时
   */
  public boolean matches(WalletIntent intent) {
    Objects.requireNonNull(intent, "intent");
    return walletIntentId.equals(intent.walletIntentId())
        && accountId.equals(intent.accountId())
        && requestedWalletDebit.equals(intent.requestedWalletDebit())
        && mode == intent.mode()
        && Objects.equals(repaymentIntentId, intent.repaymentIntentId().orElse(null));
  }
}
