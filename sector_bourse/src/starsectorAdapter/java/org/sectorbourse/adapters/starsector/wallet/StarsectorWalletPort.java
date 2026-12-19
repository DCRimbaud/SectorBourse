/*
 * 职责：在战役主线程观察玩家钱包，并按 action identity 执行精确整信用点移动和结果复核。
 * 边界：PREPARED 持久化、账本分录、补偿和恢复分类由钱包 saga 拥有；本适配器只提供外部钱包侧。
 * 失败语义：线程、账户、整点量子、额度、动作冲突或写入后观察不一致都 fail closed，不自动重试未知结果。
 */
package org.sectorbourse.adapters.starsector.wallet;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.util.MutableValue;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.WalletCreditLimitPolicyV1;
import org.sectorbourse.contracts.wallet.WalletFloatConversion;
import org.sectorbourse.contracts.wallet.WalletFloatConverter;
import org.sectorbourse.contracts.wallet.WalletPort;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;
import org.sectorbourse.contracts.wallet.WalletSnapshot;

/**
 * 实时 Starsector 玩家舰队的游戏主线程钱包适配器。
 *
 * <p>适配器刻意保持窄边界：只观察当前钱包，并在每个 action identity 下最多执行一次精确整信用点移动。 PREPARED 持久化、账本分录、补偿和恢复分类由钱包 saga
 * 负责，这里只提供协议的外部钱包侧。
 */
public final class StarsectorWalletPort implements WalletPort {
  /** 整信用点转账量子，单位为 Money 最小单位。 */
  public static final long WALLET_QUANTUM_MINOR_UNITS = (long) Money.MONEY_SCALE;

  /** 构造时绑定的实时战役 sector。 */
  private final SectorAPI sector;

  /** 稳定外部钱包账户身份。 */
  private final String accountId;

  /** 绑定适配器时捕获的战役主线程。 */
  private final Thread campaignThread;

  /** 可编辑的钱包额度策略。 */
  private final WalletCreditLimitPolicyV1 creditLimitPolicy;

  /** 持久化意图后用于第二道防线的进程内动作证据。 */
  private final Map<String, AppliedAction> appliedActions = new HashMap<String, AppliedAction>();

  /** 创建主线程钱包适配器；参数不能为空，账户身份格式必须有效。 */
  public StarsectorWalletPort(SectorAPI sector, String accountId) {
    this(sector, accountId, WalletCreditLimitPolicyV1.extended());
  }

  /** 使用显式额度策略创建主线程钱包适配器。 */
  public StarsectorWalletPort(
      SectorAPI sector, String accountId, WalletCreditLimitPolicyV1 creditLimitPolicy) {
    this.sector = Objects.requireNonNull(sector, "sector");
    this.accountId = requireIdentifier(accountId, "accountId", 64);
    this.creditLimitPolicy = Objects.requireNonNull(creditLimitPolicy, "creditLimitPolicy");
    this.campaignThread = Thread.currentThread();
  }

  /** 观察当前玩家钱包；钱包不可用或无法精确转换时抛出异常。 */
  @Override
  public synchronized WalletSnapshot observe(String requestedAccountId)
      throws WalletSagaPortException {
    requireCampaignThread();
    requireAccount(requestedAccountId);
    WalletFloatConversion conversion = WalletFloatConverter.convert(readCredits().get());
    if (!conversion.isObserved()) {
      throw new WalletSagaPortException(
          "Starsector wallet is not convertible: " + conversion.status().name());
    }
    Money balance = Money.ofMinorUnits(conversion.requireMinorUnits());
    if (balance.minorUnits() % WALLET_QUANTUM_MINOR_UNITS != 0L) {
      throw new WalletSagaPortException(
          "Starsector wallet adapter requires a whole-credit observed balance");
    }
    requireWithinCreditLimit(balance);
    return new WalletSnapshot(accountId, balance);
  }

  /**
   * 执行一次精确整信用点移动并验证结果观察。
   *
   * <p>actionId 相同且参数一致时幂等返回；冲突、非整信用点、钱包不可用或变更后观察不一致都 fail closed。
   */
  @Override
  public synchronized void applyExact(
      String requestedAccountId, Money expectedWalletDelta, String actionId)
      throws WalletSagaPortException {
    requireCampaignThread();
    requireAccount(requestedAccountId);
    Objects.requireNonNull(expectedWalletDelta, "expectedWalletDelta");
    String requiredActionId = requireIdentifier(actionId, "actionId", 96);
    AppliedAction previous = appliedActions.get(requiredActionId);
    if (previous != null) {
      if (previous.matches(requestedAccountId, expectedWalletDelta)) {
        return;
      }
      throw new WalletSagaPortException(
          "Starsector wallet action identity was reused with different data");
    }
    if (expectedWalletDelta.isZero()) {
      throw new WalletSagaPortException("Exact wallet movement must be non-zero");
    }
    if (expectedWalletDelta.minorUnits() % WALLET_QUANTUM_MINOR_UNITS != 0L) {
      throw new WalletSagaPortException(
          "Starsector wallet adapter requires a whole-credit movement");
    }

    MutableValue credits = readCredits();
    WalletSnapshot before = observe(requestedAccountId);
    final Money target;
    try {
      target = before.balance().plus(expectedWalletDelta);
    } catch (ArithmeticException exception) {
      throw new WalletSagaPortException("Starsector wallet arithmetic overflow", exception);
    }
    if (target.isNegative()) {
      throw new WalletSagaPortException("Starsector wallet has insufficient funds");
    }
    requireWithinCreditLimit(target);

    float targetCredits = (float) (target.minorUnits() / (double) Money.MONEY_SCALE);
    WalletFloatConversion targetConversion = WalletFloatConverter.convert(targetCredits);
    if (!targetConversion.isObserved()
        || targetConversion.requireMinorUnits() != target.minorUnits()) {
      throw new WalletSagaPortException(
          "Starsector wallet target is not exactly representable at the ledger quantum");
    }

    try {
      credits.set(targetCredits);
    } catch (RuntimeException exception) {
      throw new WalletSagaPortException("Starsector wallet mutation failed", exception);
    }
    WalletSnapshot after = observe(requestedAccountId);
    if (!after.balance().equals(target)) {
      throw new WalletSagaPortException("Starsector wallet post-change observation mismatch");
    }
    appliedActions.put(
        requiredActionId, new AppliedAction(requestedAccountId, expectedWalletDelta));
  }

  private void requireAccount(String requestedAccountId) throws WalletSagaPortException {
    if (!accountId.equals(requestedAccountId)) {
      throw new WalletSagaPortException("Starsector wallet account mismatch");
    }
  }

  private void requireCampaignThread() throws WalletSagaPortException {
    if (Thread.currentThread() != campaignThread) {
      throw new WalletSagaPortException(
          "Starsector wallet may only be accessed on the campaign main thread");
    }
  }

  private void requireWithinCreditLimit(Money balance) throws WalletSagaPortException {
    if (!creditLimitPolicy.allows(balance)) {
      throw new WalletSagaPortException(
          "Starsector wallet balance exceeds configured credit limit: "
              + creditLimitPolicy.maximumBalance().minorUnits());
    }
  }

  private MutableValue readCredits() throws WalletSagaPortException {
    try {
      CampaignFleetAPI fleet = sector.getPlayerFleet();
      CargoAPI cargo = fleet == null ? null : fleet.getCargo();
      MutableValue credits = cargo == null ? null : cargo.getCredits();
      if (credits == null) {
        throw new WalletSagaPortException("Starsector player wallet is unavailable");
      }
      return credits;
    } catch (WalletSagaPortException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      throw new WalletSagaPortException("Starsector player wallet read failed", exception);
    }
  }

  private static String requireIdentifier(String value, String label, int maximumLength) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty() || value.length() > maximumLength) {
      throw new IllegalArgumentException(label + " must contain 1 to " + maximumLength + " chars");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException(label + " must contain visible ASCII without spaces");
      }
    }
    return value;
  }

  /** 不可变的进程内动作证据。 */
  private static final class AppliedAction {
    private final String accountId;
    private final Money delta;

    private AppliedAction(String accountId, Money delta) {
      this.accountId = accountId;
      this.delta = delta;
    }

    private boolean matches(String candidateAccountId, Money candidateDelta) {
      return accountId.equals(candidateAccountId) && delta.equals(candidateDelta);
    }
  }
}
