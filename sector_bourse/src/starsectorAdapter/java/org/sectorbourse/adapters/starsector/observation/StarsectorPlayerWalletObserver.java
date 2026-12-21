/*
 * 职责：在战役主线程沿公共 getter 只读观察玩家钱包，并转换为定点信用点证据。
 * 边界：禁止 setter/加减/账户同步；非整信用点、超额、时钟或钱包读取失败都返回明确 unavailable/invalid 状态。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.util.MutableValue;
import java.util.Objects;
import java.util.function.BiPredicate;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.wallet.StarsectorWalletCreditLimitPolicyProjectionV1;
import org.sectorbourse.adapters.starsector.wallet.StarsectorWalletCreditLimitSettings;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.GameWalletObservation;
import org.sectorbourse.contracts.wallet.WalletCreditLimitPolicyV1;
import org.sectorbourse.contracts.wallet.WalletFloatConversion;
import org.sectorbourse.contracts.wallet.WalletFloatConverter;

/**
 * 只读观察玩家舰队钱包。
 *
 * <p>只沿公共链 {@code SectorAPI.getPlayerFleet()}、{@code getCargo()}、{@code getCredits()} 和 {@code
 * MutableValue.get()} 读取，不调用任何钱包 setter、加减或账户同步方法。公共战役对象未承诺线程安全， 因此必须在战役主线程调用。
 */
public final class StarsectorPlayerWalletObserver {
  /** 默认整信用点转账量子，单位为 Money 最小单位。 */
  public static final long DEFAULT_WALLET_QUANTUM_MINOR_UNITS =
      GameWalletObservation.DEFAULT_WALLET_QUANTUM_MINOR_UNITS;

  private final long walletQuantum;
  private final WalletCreditLimitPolicyV1 creditLimitPolicy;
  private final BiPredicate<WalletCreditLimitPolicyV1, Money> creditLimitEvaluator;

  /** 使用一个整信用点转账量子创建观察器。 */
  public StarsectorPlayerWalletObserver() {
    this(DEFAULT_WALLET_QUANTUM_MINOR_UNITS, StarsectorWalletCreditLimitSettings.load());
  }

  /** 使用显式正数转账量子创建观察器。 */
  public StarsectorPlayerWalletObserver(long walletQuantum) {
    this(walletQuantum, StarsectorWalletCreditLimitSettings.load());
  }

  /** 使用显式钱包额度策略创建观察器。 */
  public StarsectorPlayerWalletObserver(WalletCreditLimitPolicyV1 creditLimitPolicy) {
    this(DEFAULT_WALLET_QUANTUM_MINOR_UNITS, creditLimitPolicy);
  }

  /** 使用显式转账量子和额度策略创建观察器；量子必须为正。 */
  public StarsectorPlayerWalletObserver(
      long walletQuantum, WalletCreditLimitPolicyV1 creditLimitPolicy) {
    this(
        walletQuantum,
        creditLimitPolicy,
        StarsectorWalletCreditLimitPolicyProjectionV1.INSTANCE::allows);
  }

  /** 使用显式余额判定端口创建观察器，供离线边界测试注入。 */
  public StarsectorPlayerWalletObserver(
      long walletQuantum,
      WalletCreditLimitPolicyV1 creditLimitPolicy,
      BiPredicate<WalletCreditLimitPolicyV1, Money> creditLimitEvaluator) {
    this.walletQuantum = GameWalletObservation.requireValidWalletQuantum(walletQuantum);
    this.creditLimitPolicy = Objects.requireNonNull(creditLimitPolicy, "creditLimitPolicy");
    this.creditLimitEvaluator =
        Objects.requireNonNull(creditLimitEvaluator, "creditLimitEvaluator");
  }

  /** 在战役主线程捕获一次只读钱包观察；返回 observed、invalid 或 unavailable 证据。 */
  public GameWalletObservation observe(SectorAPI sector) {
    Objects.requireNonNull(sector, "sector");

    ClockObservation clock;
    try {
      clock = readClock(sector.getClock());
    } catch (RuntimeException failure) {
      clock = ClockObservation.unavailable();
    }
    if (!clock.isAvailable()) {
      return GameWalletObservation.unavailable(
          GameWalletObservation.Issue.CLOCK_UNAVAILABLE, walletQuantum, null, "");
    }

    CampaignFleetAPI fleet;
    CargoAPI cargo;
    MutableValue credits;
    try {
      fleet = sector.getPlayerFleet();
      cargo = fleet == null ? null : fleet.getCargo();
      credits = cargo == null ? null : cargo.getCredits();
    } catch (RuntimeException failure) {
      return unavailable(GameWalletObservation.Issue.WALLET_READ_FAILED, clock);
    }
    if (fleet == null || cargo == null || credits == null) {
      return unavailable(GameWalletObservation.Issue.WALLET_UNAVAILABLE, clock);
    }

    float rawCredits;
    try {
      rawCredits = credits.get();
    } catch (RuntimeException failure) {
      return unavailable(GameWalletObservation.Issue.WALLET_READ_FAILED, clock);
    }
    WalletFloatConversion conversion = WalletFloatConverter.convert(rawCredits);
    if (conversion.isObserved() && conversion.requireMinorUnits() % Money.MONEY_SCALE != 0L) {
      return unavailable(GameWalletObservation.Issue.FRACTIONAL_CREDITS, clock);
    }
    if (conversion.isObserved()) {
      final boolean allowed;
      try {
        allowed =
            creditLimitEvaluator.test(
                creditLimitPolicy, Money.ofMinorUnits(conversion.requireMinorUnits()));
      } catch (RuntimeException | LinkageError failure) {
        return unavailable(GameWalletObservation.Issue.WALLET_READ_FAILED, clock);
      }
      if (!allowed) {
        return unavailable(GameWalletObservation.Issue.CREDIT_LIMIT_EXCEEDED, clock);
      }
    }
    return GameWalletObservation.fromConversion(
        conversion, walletQuantum, clock.gameDay(), clock.gameDate());
  }

  private GameWalletObservation unavailable(
      GameWalletObservation.Issue issue, ClockObservation clock) {
    return GameWalletObservation.unavailable(
        issue, walletQuantum, clock.gameDay(), clock.gameDate());
  }

  private static ClockObservation readClock(CampaignClockAPI clock) {
    if (clock == null) {
      return ClockObservation.unavailable();
    }
    long gameDay = StarsectorCampaignTime.gameDay(clock);
    String date = clock.getCycle() + "-" + clock.getMonth() + "-" + clock.getDay();
    return ClockObservation.available(gameDay, date);
  }

  private static final class ClockObservation {
    private final boolean available;
    private final long gameDay;
    private final String gameDate;

    private ClockObservation(boolean available, long gameDay, String gameDate) {
      this.available = available;
      this.gameDay = gameDay;
      this.gameDate = gameDate;
    }

    private static ClockObservation available(long gameDay, String gameDate) {
      return new ClockObservation(true, gameDay, gameDate);
    }

    private static ClockObservation unavailable() {
      return new ClockObservation(false, 0L, "");
    }

    private boolean isAvailable() {
      return available;
    }

    private long gameDay() {
      return gameDay;
    }

    private String gameDate() {
      return gameDate;
    }
  }
}
