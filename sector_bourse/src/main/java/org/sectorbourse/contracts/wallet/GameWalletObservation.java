/*
 * 职责：承载 Rust ABI152 投影的钱包观察状态、原始证据、战役时间和规范 SHA-256。
 * 边界：Java 只保存不可变字段；分类、有效性和哈希均由 Rust 单源计算。
 */
package org.sectorbourse.contracts.wallet;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import org.sectorbourse.contracts.ledger.Money;
import sxb.protocol.SxbOp152ProjectWalletObservationRequestV1T;
import sxb.protocol.SxbOp152ProjectWalletObservationResultV1T;

/**
 * 一次只读玩家舰队钱包观察的不可变证据。
 *
 * <p>该观察不是账本余额，也不执行任何账户同步。观察到的 值携带规范源文本、原始 binary32 位模式、固定刻度的最小货币单位、 转账量子、确定性源哈希以及战役时间。无效或不可用的钱包
 * 输入仍会被显式分类，因此下游 saga 代码不会将其误认为零信用点。
 *
 * <p>{@link #walletQuantum()} 是以 Money 最小货币单位表示的请求转账粒度。它并不 声称 Starsector 的 {@code float}
 * 能以该粒度表示每个余额或增量。 在未来钱包变更之后，由此观察到的增量仍是权威的。
 */
public final class GameWalletObservation {
  /** 默认转账量子为一个整信用点，以 Money 最小货币单位表示。 */
  public static final long DEFAULT_WALLET_QUANTUM_MINOR_UNITS = (long) Money.MONEY_SCALE;

  /** 此观察的高层可用性。 */
  public enum Status {
    /** 钱包值有效且已捕获战役时间。 */
    OBSERVED,

    /** 无法读取所需的 Starsector 对象或时钟。 */
    UNAVAILABLE,

    /** 读取到了钱包值，但无法将其表示为有效的账本余额。 */
    INVALID
  }

  /** 与 {@link Status} 关联的具体原因。 */
  public enum Issue {
    /** 未发现问题。 */
    NONE,

    /** 玩家舰队、货舱或可变信用点对象不存在。 */
    WALLET_UNAVAILABLE,

    /** 读取玩家舰队钱包时发生运行时失败。 */
    WALLET_READ_FAILED,

    /** 战役时钟不存在或无法读取。 */
    CLOCK_UNAVAILABLE,

    /** 原始钱包值为 {@code NaN} 或无穷大。 */
    NON_FINITE,

    /** 原始钱包值低于零。 */
    NEGATIVE,

    /** 舍入后的值无法容纳于 {@code long} 最小货币单位。 */
    OUT_OF_RANGE,

    /** 观察到的余额超出已配置的钱包信用点额度策略。 */
    CREDIT_LIMIT_EXCEEDED,

    /** 观察到的钱包余额不是整数个信用点。 */
    FRACTIONAL_CREDITS
  }

  private final Status status;
  private final Issue issue;
  private final String rawCreditsText;
  private final Integer rawCreditsBits;
  private final boolean rawFloatRoundTripsExactly;
  private final Long minorUnits;
  private final long walletQuantum;
  private final Long gameDay;
  private final String gameDate;
  private final String sourceHash;

  /** 创建经过验证的观察证据。 */
  private GameWalletObservation(
      Status status,
      Issue issue,
      String rawCreditsText,
      Integer rawCreditsBits,
      boolean rawFloatRoundTripsExactly,
      Long minorUnits,
      long walletQuantum,
      Long gameDay,
      String gameDate,
      String sourceHash) {
    this.status = Objects.requireNonNull(status, "status");
    this.issue = Objects.requireNonNull(issue, "issue");
    this.rawCreditsText = rawCreditsText;
    this.rawCreditsBits = rawCreditsBits;
    this.rawFloatRoundTripsExactly = rawFloatRoundTripsExactly;
    this.minorUnits = minorUnits;
    this.walletQuantum = walletQuantum;
    this.gameDay = gameDay;
    this.gameDate = gameDate == null ? "" : gameDate;
    this.sourceHash = requireText(sourceHash, "sourceHash");
  }

  /**
   * 从纯钱包转换创建观察。
   *
   * @param conversion 经过验证的 {@code float} 转换
   * @param walletQuantum 以 Money 最小货币单位表示的正转账量子
   * @param gameDay 随钱包一起观察到的非负战役日索引
   * @param gameDate 与区域设置无关的战役日期文本
   * @return 已观察或无效的不可变钱包证据
   * @throws NullPointerException 当必需参数为 {@code null} 时
   * @throws IllegalArgumentException 当量子或日期无效时
   */
  public static GameWalletObservation fromConversion(
      WalletFloatConversion conversion, long walletQuantum, long gameDay, String gameDate) {
    Objects.requireNonNull(conversion, "conversion");
    SxbOp152ProjectWalletObservationRequestV1T request =
        WalletObservationProtocolV1.request("PROJECT_OBSERVATION_FLOAT");
    request.setHasObservedValue(true);
    request.setObservedValue(Float.intBitsToFloat(conversion.rawBits()));
    request.setWalletQuantum(walletQuantum);
    request.setHasGameDay(true);
    request.setGameDay(gameDay);
    request.setGameDate(gameDate == null ? "" : gameDate);
    return fromWire(WalletObservationProtocolV1.invoke(request), walletQuantum);
  }

  /**
   * 创建不可用观察，不虚构钱包或账本金额。
   *
   * @param issue 钱包不可用或时钟不可用的原因
   * @param walletQuantum 以 Money 最小货币单位表示的正转账量子
   * @param gameDay 非负战役日索引，不可用时为 {@code null}
   * @param gameDate 与区域设置无关的战役日期，不可用时为 {@code null}
   * @return 不可用的不可变钱包证据
   * @throws IllegalArgumentException 当问题或量子无效时
   */
  public static GameWalletObservation unavailable(
      Issue issue, long walletQuantum, Long gameDay, String gameDate) {
    Objects.requireNonNull(issue, "issue");
    SxbOp152ProjectWalletObservationRequestV1T request =
        WalletObservationProtocolV1.request("PROJECT_OBSERVATION_UNAVAILABLE");
    request.setWalletQuantum(walletQuantum);
    request.setUnavailableIssue(issue.name());
    if (gameDay != null) {
      request.setHasGameDay(true);
      request.setGameDay(gameDay.longValue());
    }
    request.setGameDate(gameDate == null ? "" : gameDate);
    return fromWire(WalletObservationProtocolV1.invoke(request), walletQuantum);
  }

  /**
   * 验证观察中使用的转账量子。
   *
   * @param walletQuantum 以 Money 最小货币单位表示的候选量子
   * @return 经过验证的量子
   * @throws IllegalArgumentException 当量子不为正时
   */
  public static long requireValidWalletQuantum(long walletQuantum) {
    SxbOp152ProjectWalletObservationRequestV1T request =
        WalletObservationProtocolV1.request("VALIDATE_WALLET_QUANTUM");
    request.setWalletQuantum(walletQuantum);
    WalletObservationProtocolV1.invoke(request);
    return walletQuantum;
  }

  /**
   * 返回观察状态。
   *
   * @return 观察状态
   */
  public Status status() {
    return status;
  }

  /**
   * 返回具体的观察问题。
   *
   * @return 问题；对于已观察的值为 {@link Issue#NONE}
   */
  public Issue issue() {
    return issue;
  }

  /**
   * 测试钱包金额和战役时间是否可安全用于下游处理。
   *
   * @return 仅当状态为 {@link Status#OBSERVED} 时为 {@code true}
   */
  public boolean isObserved() {
    return status == Status.OBSERVED;
  }

  /**
   * 返回规范源钱包文本。
   *
   * @return 规范的 {@link Float#toString(float)} 输出；未读取到值时为空
   */
  public Optional<String> rawCreditsText() {
    return Optional.ofNullable(rawCreditsText);
  }

  /**
   * 返回原始钱包 binary32 位。
   *
   * @return 捕获的位；未读取到值时为空
   */
  public OptionalInt rawCreditsBits() {
    return rawCreditsBits == null ? OptionalInt.empty() : OptionalInt.of(rawCreditsBits.intValue());
  }

  /**
   * 测试规范源文本能否复现捕获的 binary32 位。
   *
   * @return 当往返相等性已验证时为 {@code true}
   */
  public boolean rawFloatRoundTripsExactly() {
    return rawFloatRoundTripsExactly;
  }

  /**
   * 返回以万分之一信用点表示的转换后钱包金额。
   *
   * @return 固定刻度金额；不可用或无效值时为空
   */
  public OptionalLong minorUnits() {
    return minorUnits == null ? OptionalLong.empty() : OptionalLong.of(minorUnits.longValue());
  }

  /**
   * 返回转换后的钱包金额并拒绝不可用的观察。
   *
   * @return 固定刻度钱包金额
   * @throws IllegalStateException 当状态不是 {@link Status#OBSERVED} 时
   */
  public long requireMinorUnits() {
    if (minorUnits == null) {
      throw new IllegalStateException("Wallet amount is not observed: " + issue);
    }
    return minorUnits.longValue();
  }

  /**
   * 返回以 Money 最小货币单位表示的请求转账量子。
   *
   * @return 正的转账粒度
   */
  public long walletQuantum() {
    return walletQuantum;
  }

  /**
   * 返回随钱包一起观察到的非负战役日索引。
   *
   * @return 战役日索引；时钟不可用时为空
   */
  public OptionalLong gameDay() {
    return gameDay == null ? OptionalLong.empty() : OptionalLong.of(gameDay.longValue());
  }

  /**
   * 返回与区域设置无关的战役日期。
   *
   * @return 规范的战役日期文本；不可用时为空字符串
   */
  public String gameDate() {
    return gameDate;
  }

  /**
   * 返回所有观察证据的确定性 SHA-256 哈希。
   *
   * @return 小写 SHA-256 源哈希
   */
  public String sourceHash() {
    return sourceHash;
  }

  /**
   * 比较所有观察证据。
   *
   * @param other 候选对象
   * @return 当每个观察字段都相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof GameWalletObservation)) {
      return false;
    }
    GameWalletObservation that = (GameWalletObservation) other;
    return status == that.status
        && issue == that.issue
        && Objects.equals(rawCreditsText, that.rawCreditsText)
        && Objects.equals(rawCreditsBits, that.rawCreditsBits)
        && rawFloatRoundTripsExactly == that.rawFloatRoundTripsExactly
        && Objects.equals(minorUnits, that.minorUnits)
        && walletQuantum == that.walletQuantum
        && Objects.equals(gameDay, that.gameDay)
        && gameDate.equals(that.gameDate)
        && sourceHash.equals(that.sourceHash);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        status,
        issue,
        rawCreditsText,
        rawCreditsBits,
        rawFloatRoundTripsExactly,
        minorUnits,
        walletQuantum,
        gameDay,
        gameDate,
        sourceHash);
  }

  /**
   * 返回诊断性钱包证据，不包含修改实时钱包的建议。
   *
   * @return 观察字段和源哈希
   */
  @Override
  public String toString() {
    return "GameWalletObservation{status="
        + status
        + ", issue="
        + issue
        + ", rawCreditsText="
        + rawCreditsText
        + ", rawCreditsBits="
        + (rawCreditsBits == null ? null : Integer.toHexString(rawCreditsBits.intValue()))
        + ", rawFloatRoundTripsExactly="
        + rawFloatRoundTripsExactly
        + ", minorUnits="
        + minorUnits
        + ", walletQuantum="
        + walletQuantum
        + ", gameDay="
        + gameDay
        + ", gameDate="
        + gameDate
        + ", sourceHash="
        + sourceHash
        + '}';
  }

  private static GameWalletObservation fromWire(
      SxbOp152ProjectWalletObservationResultV1T source, long walletQuantum) {
    Objects.requireNonNull(source, "source");
    Status status = parseStatus(source.getObservationStatus());
    Issue issue = parseIssue(source.getObservationIssue());
    String rawText = source.getHasObservationRawText() ? source.getObservationRawText() : null;
    Integer rawBits =
        source.getHasObservationRawBits() ? Integer.valueOf(source.getObservationRawBits()) : null;
    Long minorUnits =
        source.getHasObservationMinorUnits()
            ? Long.valueOf(source.getObservationMinorUnits())
            : null;
    Long gameDay = source.getHasGameDay() ? Long.valueOf(source.getGameDay()) : null;
    return new GameWalletObservation(
        status,
        issue,
        rawText,
        rawBits,
        source.getRawFloatRoundTripsExactly(),
        minorUnits,
        walletQuantum,
        gameDay,
        source.getGameDate(),
        source.getSourceHash());
  }

  private static Status parseStatus(String value) {
    try {
      return Status.valueOf(requireText(value, "observationStatus"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("unknown wallet observation status: " + value, failure);
    }
  }

  private static Issue parseIssue(String value) {
    try {
      return Issue.valueOf(requireText(value, "observationIssue"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("unknown wallet observation issue: " + value, failure);
    }
  }

  private static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.trim().isEmpty()) {
      throw new IllegalStateException(label + " must not be blank");
    }
    return value;
  }
}
