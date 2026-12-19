// 供一次无玩家市场回放使用的不可变合约定义，构造时校验并派生 definitionHash。
// 内部构建冻结的 InstrumentSpec（结算模式 NONE、状态 ACTIVE、固定 schema 版本），lotSizeUnits 与 baseDailyActivityUnits
// 必须为正。
// playerParticipationPpm 限制在单位区间 [0, 1000000]，baseSpreadBps 必须非负，越界抛出 IllegalArgumentException。
// 通过 CanonicalReplayHash.definition 计算小写 SHA-256 定义哈希。

package org.sectorbourse.contracts.market.replay;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.InstrumentKind;
import org.sectorbourse.contracts.market.InstrumentSpec;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.market.SettlementMode;

/** 不可变的合约定义，供一次无玩家市场回放使用。 */
public final class NoPlayerMarketInstrumentDefinitionV1 {
  private final InstrumentSpec instrumentSpec;
  private final Price initialCleanMark;
  private final Quantity baseDailyActivityUnits;
  private final RatePpm playerParticipationPpm;
  private final RateBps baseSpreadBps;
  private final String definitionHash;

  private NoPlayerMarketInstrumentDefinitionV1(
      String instrumentId,
      InstrumentKind kind,
      String code,
      Price initialCleanMark,
      Quantity lotSizeUnits,
      Price tickSize,
      Quantity baseDailyActivityUnits,
      RatePpm playerParticipationPpm,
      RateBps baseSpreadBps) {
    if (Objects.requireNonNull(lotSizeUnits, "lotSizeUnits").units() <= 0L) {
      throw new IllegalArgumentException("lotSizeUnits must be positive");
    }
    if (Objects.requireNonNull(baseDailyActivityUnits, "baseDailyActivityUnits").units() <= 0L) {
      throw new IllegalArgumentException("baseDailyActivityUnits must be positive");
    }
    this.instrumentSpec =
        InstrumentSpec.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            instrumentId,
            kind,
            code,
            lotSizeUnits,
            tickSize,
            OptionalLong.empty(),
            SettlementMode.NONE,
            "margin.standard",
            "liquidity.replay",
            "sxb.market.instrument.replay",
            InstrumentStatus.ACTIVE,
            Optional.empty());
    this.initialCleanMark = Objects.requireNonNull(initialCleanMark, "initialCleanMark");
    this.baseDailyActivityUnits = baseDailyActivityUnits;
    this.playerParticipationPpm =
        requireUnitInterval(playerParticipationPpm, "playerParticipationPpm");
    this.baseSpreadBps = requireNonNegative(baseSpreadBps, "baseSpreadBps");
    this.definitionHash = CanonicalReplayHash.definition(this);
  }

  /**
   * 创建一个经过校验的回放合约定义。
   *
   * @param instrumentId 规范化的合约标识
   * @param kind Stage 2A 股票或指数类型
   * @param code 规范化的大写代码
   * @param initialCleanMark 正的开盘干净标记价
   * @param lotSizeUnits 正的每手手数
   * @param tickSize 正的价格 tick
   * @param baseDailyActivityUnits 正的每日基础合成活跃度
   * @param playerParticipationPpm 单位区间内冻结的玩家参与度
   * @param baseSpreadBps 非负的基础价差
   * @return 带有派生哈希的不可变定义
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果某个字段无效
   */
  public static NoPlayerMarketInstrumentDefinitionV1 create(
      String instrumentId,
      InstrumentKind kind,
      String code,
      Price initialCleanMark,
      Quantity lotSizeUnits,
      Price tickSize,
      Quantity baseDailyActivityUnits,
      RatePpm playerParticipationPpm,
      RateBps baseSpreadBps) {
    return new NoPlayerMarketInstrumentDefinitionV1(
        instrumentId,
        kind,
        code,
        initialCleanMark,
        lotSizeUnits,
        tickSize,
        baseDailyActivityUnits,
        playerParticipationPpm,
        baseSpreadBps);
  }

  /**
   * 返回规范化的合约标识。
   *
   * @return 合约 ID
   */
  public String instrumentId() {
    return instrumentSpec.instrumentId();
  }

  /**
   * 返回 Stage 2A 合约类型。
   *
   * @return 股票或指数类型
   */
  public InstrumentKind instrumentKind() {
    return instrumentSpec.kind();
  }

  /**
   * 返回冻结的合约规格。
   *
   * @return 不可变规格
   */
  /**
   * 返回派生的合约规格哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String instrumentSpecHash() {
    return instrumentSpec.instrumentSpecHash();
  }

  /**
   * 返回初始干净标记价。
   *
   * @return 正的价格
   */
  public Price initialCleanMark() {
    return initialCleanMark;
  }

  /**
   * 返回正的每手手数。
   *
   * @return 手数数量
   */
  public Quantity lotSizeUnits() {
    return instrumentSpec.lotSizeUnits();
  }

  /**
   * 返回正的价格 tick。
   *
   * @return tick 大小
   */
  public Price tickSize() {
    return instrumentSpec.tickSize();
  }

  /**
   * 返回每日基础合成活跃度。
   *
   * @return 正的数量
   */
  public Quantity baseDailyActivityUnits() {
    return baseDailyActivityUnits;
  }

  /**
   * 返回冻结的玩家参与度。
   *
   * @return 单位区间内的参与度
   */
  public RatePpm playerParticipationPpm() {
    return playerParticipationPpm;
  }

  /**
   * 返回基础价差。
   *
   * @return 非负比率
   */
  public RateBps baseSpreadBps() {
    return baseSpreadBps;
  }

  /**
   * 返回派生的定义哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String definitionHash() {
    return definitionHash;
  }

  private static RatePpm requireUnitInterval(RatePpm value, String label) {
    Objects.requireNonNull(value, label);
    if (value.ppm() < 0L || value.ppm() > RatePpm.UNIT_INTERVAL_MAX_PPM) {
      throw new IllegalArgumentException(label + " must be in [0, 1000000]");
    }
    return value;
  }

  private static RateBps requireNonNegative(RateBps value, String label) {
    Objects.requireNonNull(value, label);
    if (value.minorUnits() < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }
}
