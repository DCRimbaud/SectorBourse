/*
 * 职责：具有操作级幂等性的确定性本地钱包适配器。 该适配器仅用于离线测试和原型。它没有连接到 Starsector 玩家舰队，不读取正式保存，并且从不通过全局单例持续存在。
 * 边界：钱包 saga 拥有 intent、journal 和补偿权威；外部钱包写入必须幂等，未知结果不得自动重试。
 */
package org.sectorbourse.modules.accounting.wallet;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.WalletPort;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;
import org.sectorbourse.contracts.wallet.WalletSnapshot;

/**
 * 具有操作级幂等性的确定性本地钱包适配器。
 *
 * <p>该适配器仅用于离线测试和原型。它没有连接到 Starsector 玩家舰队，不读取正式保存，并且从不通过全局单例持续存在。
 */
public final class InMemoryWalletPort implements WalletPort {
  /** 当前非负余额由外部钱包账户输入。 */
  private final Map<String, Money> balances;

  /** 先前应用的操作身份及其确切的结果证据。 */
  private final Map<String, AppliedAction> appliedActions;

  /**
   * 从初始非负余额创建本地钱包。
   *
   * @param initialBalances 在构建时复制的账户余额分录
   * @throws NullPointerException 如果地图或条目是 {@code null}
   * @throws IllegalArgumentException 如果帐户格式错误或余额为负数
   */
  public InMemoryWalletPort(Map<String, Money> initialBalances) {
    Objects.requireNonNull(initialBalances, "initialBalances");
    balances = new HashMap<String, Money>();
    appliedActions = new HashMap<String, AppliedAction>();
    for (Map.Entry<String, Money> entry : initialBalances.entrySet()) {
      WalletSnapshot snapshot =
          new WalletSnapshot(
              Objects.requireNonNull(entry.getKey(), "walletAccountId"),
              Objects.requireNonNull(entry.getValue(), "walletBalance"));
      balances.put(snapshot.accountId(), snapshot.balance());
    }
  }

  /**
   * 观察一个本地钱包余额而不改变它。
   *
   * @param accountId 稳定的外部钱包账户身份
   * @return 不可变的当前快照
   * @throws WalletSagaPortException 如果帐户未知
   */
  @Override
  public synchronized WalletSnapshot observe(String accountId) throws WalletSagaPortException {
    Money balance = balances.get(Objects.requireNonNull(accountId, "accountId"));
    if (balance == null) {
      throw new WalletSagaPortException("Unknown local wallet account: " + accountId);
    }
    return new WalletSnapshot(accountId, balance);
  }

  /**
   * 为每个动作标识应用一次局部运动。
   *
   * @param accountId 稳定的外部钱包账户身份
   * @param expectedWalletDelta 精确的非零有符号运动
   * @param actionId 稳定幂等性恒等式
   * @throws WalletSagaPortException 如果运动是冲突的、未知的或负担不起的
   */
  @Override
  public synchronized void applyExact(String accountId, Money expectedWalletDelta, String actionId)
      throws WalletSagaPortException {
    Objects.requireNonNull(expectedWalletDelta, "expectedWalletDelta");
    AppliedAction previous = appliedActions.get(Objects.requireNonNull(actionId, "actionId"));
    if (previous != null) {
      if (previous.matches(accountId, expectedWalletDelta)) {
        return;
      }
      throw new WalletSagaPortException("Wallet action identity was reused with different data");
    }
    Money current = balances.get(Objects.requireNonNull(accountId, "accountId"));
    if (current == null) {
      throw new WalletSagaPortException("Unknown local wallet account: " + accountId);
    }
    if (expectedWalletDelta.isZero()) {
      throw new WalletSagaPortException("Exact wallet movement must be non-zero");
    }
    final Money next;
    try {
      next = current.plus(expectedWalletDelta);
    } catch (ArithmeticException exception) {
      throw new WalletSagaPortException("Wallet balance arithmetic overflow", exception);
    }
    if (next.isNegative()) {
      throw new WalletSagaPortException("Local wallet has insufficient funds");
    }
    balances.put(accountId, next);
    appliedActions.put(actionId, new AppliedAction(accountId, expectedWalletDelta));
  }

  /** 一个动作身份的不可变重放证据。 */
  private static final class AppliedAction {
    /** 帐户因该操作而移动。 */
    private final String accountId;

    /** 动作应用的精确签名运动。 */
    private final Money delta;

    /** 创建不可变的行动证据。 */
    private AppliedAction(String accountId, Money delta) {
      this.accountId = accountId;
      this.delta = delta;
    }

    /** 测试重复的操作请求是否逐字节等效。 */
    private boolean matches(String candidateAccountId, Money candidateDelta) {
      return accountId.equals(candidateAccountId) && delta.equals(candidateDelta);
    }
  }
}
