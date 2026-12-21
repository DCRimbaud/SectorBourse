/*
 * 职责：在战役主线程读取玩家钱包余额，并按 Rust 提供的精确变动和稳定 token 执行一次
 * MutableValue.set(float) 后复核余额。
 * 边界：不规划金额、账户、优先级、账本分录或幂等身份；这些完全由 Rust owner 短事务决定。
 * 失败语义：提交前可证明未变化时返回 NOT_APPLIED；写入调用或写后观察无法证明时返回 UNKNOWN，
 * 调用方不得自动重试。
 */
package org.sectorbourse.adapters.starsector.wallet;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.util.MutableValue;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiPredicate;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.WalletCreditLimitPolicyV1;
import org.sectorbourse.contracts.wallet.WalletFloatConversion;
import org.sectorbourse.contracts.wallet.WalletFloatConverter;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletHostPortV1;

/**
 * 实时 Starsector 玩家钱包的薄宿主边界。
 *
 * <p>该适配器只观察余额并执行 Rust 已经规划的一次精确整信用点变动。它不持有 saga、journal、计划金额或恢复状态机；宿主幂等证明必须来自 Rust 冻结的前后余额边界，
 * 进程内动作表只补充发现同一 token 的不同载荷冲突。
 */
public final class StarsectorWalletPort implements WalletHostPortV1 {
  /** 整信用点转账量子，单位为 Money 最小单位。 */
  public static final long WALLET_QUANTUM_MINOR_UNITS = (long) Money.MONEY_SCALE;

  private final SectorAPI sector;
  private final String accountId;
  private final Thread campaignThread;
  private final WalletCreditLimitPolicyV1 creditLimitPolicy;
  private final BiPredicate<WalletCreditLimitPolicyV1, Money> creditLimitEvaluator;
  private final Map<String, AppliedAction> appliedActions = new HashMap<String, AppliedAction>();

  /** 创建使用扩展额度默认策略的主线程钱包适配器。 */
  public StarsectorWalletPort(SectorAPI sector, String accountId) {
    this(sector, accountId, StarsectorWalletCreditLimitSettings.load());
  }

  /** 使用显式额度策略创建主线程钱包适配器。 */
  public StarsectorWalletPort(
      SectorAPI sector, String accountId, WalletCreditLimitPolicyV1 creditLimitPolicy) {
    this(
        sector,
        accountId,
        creditLimitPolicy,
        StarsectorWalletCreditLimitPolicyProjectionV1.INSTANCE::allows);
  }

  /** 使用显式额度策略与余额判定端口创建适配器，供离线边界测试注入。 */
  StarsectorWalletPort(
      SectorAPI sector,
      String accountId,
      WalletCreditLimitPolicyV1 creditLimitPolicy,
      BiPredicate<WalletCreditLimitPolicyV1, Money> creditLimitEvaluator) {
    this.sector = Objects.requireNonNull(sector, "sector");
    this.accountId = requireIdentifier(accountId, "accountId", 64);
    this.creditLimitPolicy = Objects.requireNonNull(creditLimitPolicy, "creditLimitPolicy");
    this.creditLimitEvaluator =
        Objects.requireNonNull(creditLimitEvaluator, "creditLimitEvaluator");
    this.campaignThread = Thread.currentThread();
  }

  /** 观察一个精确、非负、可转换且满足额度策略的整信用点钱包余额。 */
  public synchronized Money observeExactBalance() throws ObservationException {
    requireCampaignThread();
    try {
      return readBalance(readCredits());
    } catch (ObservationException failure) {
      throw failure;
    } catch (RuntimeException failure) {
      throw new ObservationException("wallet-observation-failed", failure);
    }
  }

  /**
   * 按稳定 token 执行一次精确钱包变动。
   *
   * <p>同一稳定 token 携带相同账户和变动时幂等返回 APPLIED，attemptId 不扩大去重范围。 所有提交前检查失败返回
   * NOT_APPLIED；写入调用异常或写后无法精确证明目标余额返回 UNKNOWN，调用方必须 fail closed。
   */
  public synchronized ApplyResultV1 applyExactOnce(
      String requestedAccountId,
      Money expectedBalanceBefore,
      Money expectedBalanceAfter,
      Money expectedWalletDelta,
      String idempotencyToken,
      String attemptId) {
    if (Thread.currentThread() != campaignThread) {
      return ApplyResultV1.notApplied("wallet-thread-mismatch");
    }
    if (requestedAccountId == null || !accountId.equals(requestedAccountId)) {
      return ApplyResultV1.notApplied("wallet-account-mismatch");
    }
    final String token;
    try {
      token = requireIdentifier(idempotencyToken, "idempotencyToken", 128);
      requireIdentifier(attemptId, "attemptId", 128);
    } catch (RuntimeException failure) {
      return ApplyResultV1.notApplied("wallet-invalid-identity");
    }
    if (expectedWalletDelta == null) {
      return ApplyResultV1.notApplied("wallet-missing-delta");
    }
    if (expectedBalanceBefore == null || expectedBalanceAfter == null) {
      return ApplyResultV1.notApplied("wallet-missing-balance-bounds");
    }
    if (expectedWalletDelta.isZero()) {
      return ApplyResultV1.notApplied("wallet-zero-delta");
    }
    if (expectedWalletDelta.minorUnits() % WALLET_QUANTUM_MINOR_UNITS != 0L) {
      return ApplyResultV1.notApplied("wallet-non-whole-credit-delta");
    }
    if (expectedBalanceBefore.isNegative()
        || expectedBalanceAfter.isNegative()
        || expectedBalanceBefore.minorUnits() % WALLET_QUANTUM_MINOR_UNITS != 0L
        || expectedBalanceAfter.minorUnits() % WALLET_QUANTUM_MINOR_UNITS != 0L) {
      return ApplyResultV1.notApplied("wallet-invalid-balance-bounds");
    }
    try {
      if (!expectedBalanceBefore.plus(expectedWalletDelta).equals(expectedBalanceAfter)) {
        return ApplyResultV1.notApplied("wallet-inconsistent-balance-bounds");
      }
    } catch (ArithmeticException failure) {
      return ApplyResultV1.notApplied("wallet-arithmetic-overflow");
    }
    AppliedAction previous = appliedActions.get(token);
    if (previous != null) {
      if (!previous.matches(
          accountId, expectedBalanceBefore, expectedBalanceAfter, expectedWalletDelta)) {
        return ApplyResultV1.unknown("wallet-idempotency-conflict");
      }
    }

    final MutableValue credits;
    final Money before;
    try {
      credits = readCredits();
      before = readBalance(credits);
    } catch (ObservationException failure) {
      return ApplyResultV1.notApplied(failure.diagnosticCode());
    } catch (RuntimeException failure) {
      return ApplyResultV1.notApplied("wallet-preflight-read-failed");
    }
    if (before.equals(expectedBalanceAfter)) {
      appliedActions.put(
          token,
          new AppliedAction(
              accountId, expectedBalanceBefore, expectedBalanceAfter, expectedWalletDelta));
      return ApplyResultV1.applied(true);
    }
    if (previous != null) {
      return ApplyResultV1.unknown("wallet-replay-balance-conflict");
    }
    if (!before.equals(expectedBalanceBefore)) {
      return ApplyResultV1.unknown("wallet-balance-conflict");
    }
    try {
      requireWithinCreditLimit(expectedBalanceAfter);
    } catch (ObservationException failure) {
      return ApplyResultV1.notApplied(failure.diagnosticCode());
    }

    float targetCredits = (float) (expectedBalanceAfter.minorUnits() / (double) Money.MONEY_SCALE);
    WalletFloatConversion targetConversion = WalletFloatConverter.convert(targetCredits);
    if (!targetConversion.isObserved()
        || targetConversion.requireMinorUnits() != expectedBalanceAfter.minorUnits()) {
      return ApplyResultV1.notApplied("wallet-target-not-representable");
    }

    try {
      credits.set(targetCredits);
    } catch (RuntimeException failure) {
      return ApplyResultV1.unknown("wallet-mutation-result-unknown");
    }

    final Money after;
    try {
      after = readBalance(readCredits());
    } catch (ObservationException failure) {
      return ApplyResultV1.unknown("wallet-post-observe-unknown");
    } catch (RuntimeException failure) {
      return ApplyResultV1.unknown("wallet-post-observe-unknown");
    }
    if (after.equals(expectedBalanceAfter)) {
      appliedActions.put(
          token,
          new AppliedAction(
              accountId, expectedBalanceBefore, expectedBalanceAfter, expectedWalletDelta));
      return ApplyResultV1.applied(false);
    }
    if (after.equals(expectedBalanceBefore)) {
      return ApplyResultV1.notApplied("wallet-mutation-not-applied");
    }
    return ApplyResultV1.unknown("wallet-post-balance-mismatch");
  }

  private void requireCampaignThread() throws ObservationException {
    if (Thread.currentThread() != campaignThread) {
      throw new ObservationException("wallet-thread-mismatch", null);
    }
  }

  private void requireWithinCreditLimit(Money balance) throws ObservationException {
    final boolean allowed;
    try {
      allowed = creditLimitEvaluator.test(creditLimitPolicy, balance);
    } catch (RuntimeException | LinkageError failure) {
      throw new ObservationException("wallet-credit-limit-unavailable", failure);
    }
    if (!allowed) {
      throw new ObservationException("wallet-credit-limit-exceeded", null);
    }
  }

  private Money readBalance(MutableValue credits) throws ObservationException {
    final float observed;
    try {
      observed = credits.get();
    } catch (RuntimeException failure) {
      throw new ObservationException("wallet-read-failed", failure);
    }
    WalletFloatConversion conversion = WalletFloatConverter.convert(observed);
    if (!conversion.isObserved()) {
      throw new ObservationException("wallet-not-convertible-" + conversion.status().name(), null);
    }
    Money balance = Money.ofMinorUnits(conversion.requireMinorUnits());
    if (balance.minorUnits() % WALLET_QUANTUM_MINOR_UNITS != 0L) {
      throw new ObservationException("wallet-non-whole-credit-balance", null);
    }
    requireWithinCreditLimit(balance);
    return balance;
  }

  private MutableValue readCredits() throws ObservationException {
    try {
      CampaignFleetAPI fleet = sector.getPlayerFleet();
      CargoAPI cargo = fleet == null ? null : fleet.getCargo();
      MutableValue credits = cargo == null ? null : cargo.getCredits();
      if (credits == null) {
        throw new ObservationException("wallet-unavailable", null);
      }
      return credits;
    } catch (ObservationException failure) {
      throw failure;
    } catch (RuntimeException failure) {
      throw new ObservationException("wallet-read-failed", failure);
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

  /** 不可变的进程内 token 证据；跨重载幂等仍由余额前后边界证明，attemptId 不参与去重范围。 */
  private static final class AppliedAction {
    private final String accountId;
    private final Money before;
    private final Money after;
    private final Money delta;

    private AppliedAction(String accountId, Money before, Money after, Money delta) {
      this.accountId = accountId;
      this.before = before;
      this.after = after;
      this.delta = delta;
    }

    private boolean matches(
        String candidateAccountId,
        Money candidateBefore,
        Money candidateAfter,
        Money candidateDelta) {
      return accountId.equals(candidateAccountId)
          && before.equals(candidateBefore)
          && after.equals(candidateAfter)
          && delta.equals(candidateDelta);
    }
  }
}
