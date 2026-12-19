// 单个已完成无玩家回放日的不可变按品种汇总，构造时校验并派生 summaryHash。
// 无玩家不变量：fillSequence、dailyPlayerConsumed 及 closingTickConsumed 各元素必须为零，schema 与编码版本固定为 1。
// 持有开盘/收盘干净标记、最终买卖价、合成流动性、收盘 tick 游标及多个状态哈希引用，closingTickConsumed 深拷贝为不可变列表。
// 通过 CanonicalReplayHash.instrumentDaySummary 计算小写 SHA-256 汇总哈希，字段无效抛出 IllegalArgumentException 或
// NullPointerException。

package org.sectorbourse.contracts.market.replay;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.market.InstrumentKind;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;

/** 单个已完成回放日的不可变按品种汇总。 */
public final class NoPlayerMarketInstrumentDaySummaryV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String instrumentId;
  private final InstrumentKind instrumentKind;
  private final Price openingCleanMark;
  private final Price closingCleanMark;
  private final Price finalBid;
  private final Price finalAsk;
  private final Quantity dailyActivityVolume;
  private final Quantity frozenDailyPlayerBudget;
  private final Quantity dailyPlayerConsumed;
  private final long fillSequence;
  private final String closingDayStateHash;
  private final long closingTickCursor;
  private final List<Quantity> closingTickConsumed;
  private final Quantity remainingSyntheticLiquidity;
  private final String participantCoverageHash;
  private final String finalSnapshotHash;
  private final String finalBaseSnapshotHash;
  private final String firstImpactStateHash;
  private final String finalImpactStateHash;
  private final String firstBasePreviousHash;
  private final String firstParticipantPreviousLiquidityHash;
  private final String summaryHash;

  private NoPlayerMarketInstrumentDaySummaryV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      InstrumentKind instrumentKind,
      Price openingCleanMark,
      Price closingCleanMark,
      Price finalBid,
      Price finalAsk,
      Quantity dailyActivityVolume,
      Quantity frozenDailyPlayerBudget,
      Quantity dailyPlayerConsumed,
      long fillSequence,
      String closingDayStateHash,
      long closingTickCursor,
      List<Quantity> closingTickConsumed,
      Quantity remainingSyntheticLiquidity,
      String participantCoverageHash,
      String finalSnapshotHash,
      String finalBaseSnapshotHash,
      String firstImpactStateHash,
      String finalImpactStateHash,
      String firstBasePreviousHash,
      String firstParticipantPreviousLiquidityHash) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    ReplayContractText.requireNonNegative(fillSequence, "fillSequence");
    if (fillSequence != 0L) {
      throw new IllegalArgumentException("fillSequence must be zero for no-player replay");
    }
    ReplayContractText.requireNonNegative(closingTickCursor, "closingTickCursor");
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.instrumentId = ReplayContractText.requireStableId(instrumentId, "instrumentId");
    this.instrumentKind = Objects.requireNonNull(instrumentKind, "instrumentKind");
    this.openingCleanMark = Objects.requireNonNull(openingCleanMark, "openingCleanMark");
    this.closingCleanMark = Objects.requireNonNull(closingCleanMark, "closingCleanMark");
    this.finalBid = Objects.requireNonNull(finalBid, "finalBid");
    this.finalAsk = Objects.requireNonNull(finalAsk, "finalAsk");
    this.dailyActivityVolume = Objects.requireNonNull(dailyActivityVolume, "dailyActivityVolume");
    this.frozenDailyPlayerBudget =
        Objects.requireNonNull(frozenDailyPlayerBudget, "frozenDailyPlayerBudget");
    this.dailyPlayerConsumed = Objects.requireNonNull(dailyPlayerConsumed, "dailyPlayerConsumed");
    if (this.dailyPlayerConsumed.units() != 0L) {
      throw new IllegalArgumentException("dailyPlayerConsumed must be zero for no-player replay");
    }
    this.fillSequence = fillSequence;
    this.closingDayStateHash =
        ReplayContractText.requireHashRef(closingDayStateHash, "closingDayStateHash");
    this.closingTickCursor = closingTickCursor;
    this.closingTickConsumed = immutableQuantities(closingTickConsumed, "closingTickConsumed");
    for (Quantity consumed : this.closingTickConsumed) {
      if (consumed.units() != 0L) {
        throw new IllegalArgumentException(
            "closingTickConsumed must contain only zero for no-player replay");
      }
    }
    this.remainingSyntheticLiquidity =
        Objects.requireNonNull(remainingSyntheticLiquidity, "remainingSyntheticLiquidity");
    this.participantCoverageHash =
        ReplayContractText.requireHashRef(participantCoverageHash, "participantCoverageHash");
    this.finalSnapshotHash =
        ReplayContractText.requireHashRef(finalSnapshotHash, "finalSnapshotHash");
    this.finalBaseSnapshotHash =
        ReplayContractText.requireHashRef(finalBaseSnapshotHash, "finalBaseSnapshotHash");
    this.firstImpactStateHash =
        ReplayContractText.requireHashRef(firstImpactStateHash, "firstImpactStateHash");
    this.finalImpactStateHash =
        ReplayContractText.requireHashRef(finalImpactStateHash, "finalImpactStateHash");
    this.firstBasePreviousHash =
        ReplayContractText.requireHashRef(firstBasePreviousHash, "firstBasePreviousHash");
    this.firstParticipantPreviousLiquidityHash =
        ReplayContractText.requireHashRef(
            firstParticipantPreviousLiquidityHash, "firstParticipantPreviousLiquidityHash");
    this.summaryHash = CanonicalReplayHash.instrumentDaySummary(this);
  }

  /**
   * 创建一个经过校验的按品种回放日汇总。
   *
   * @param schemaVersion schema 版本，固定为 1
   * @param canonicalEncodingVersion 规范编码版本，固定为 1
   * @param instrumentId 规范品种标识
   * @param instrumentKind 股票或指数类型
   * @param openingCleanMark 开盘干净标记
   * @param closingCleanMark 收盘干净标记
   * @param finalBid 最终买价
   * @param finalAsk 最终卖价
   * @param dailyActivityVolume 合成日活跃度
   * @param frozenDailyPlayerBudget 冻结的日状态玩家预算
   * @param dailyPlayerConsumed 已消耗的玩家预算，无玩家回放时为零
   * @param fillSequence 已提交的玩家成交序列，无玩家回放时为零
   * @param closingDayStateHash 最终 tick 的 LiquidityDayState 哈希
   * @param closingTickCursor 最终的下一个未处理 tick 游标
   * @param closingTickConsumed 最终的每 tick 已消耗数量
   * @param remainingSyntheticLiquidity 显式扣减后最终的合成流动性
   * @param participantCoverageHash 最终的参与者覆盖哈希
   * @param finalSnapshotHash 最终的流动性快照哈希
   * @param finalBaseSnapshotHash 最终的市场基础快照哈希
   * @param firstImpactStateHash 当日首个 tick 之前的冲击状态
   * @param finalImpactStateHash 最终的冲击状态哈希
   * @param firstBasePreviousHash 当日首个基础引用
   * @param firstParticipantPreviousLiquidityHash 首个参与者的上一个最终引用
   * @return 带派生哈希的不可变汇总
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果某个字段无效
   */
  public static NoPlayerMarketInstrumentDaySummaryV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      InstrumentKind instrumentKind,
      Price openingCleanMark,
      Price closingCleanMark,
      Price finalBid,
      Price finalAsk,
      Quantity dailyActivityVolume,
      Quantity frozenDailyPlayerBudget,
      Quantity dailyPlayerConsumed,
      long fillSequence,
      String closingDayStateHash,
      long closingTickCursor,
      List<Quantity> closingTickConsumed,
      Quantity remainingSyntheticLiquidity,
      String participantCoverageHash,
      String finalSnapshotHash,
      String finalBaseSnapshotHash,
      String firstImpactStateHash,
      String finalImpactStateHash,
      String firstBasePreviousHash,
      String firstParticipantPreviousLiquidityHash) {
    return new NoPlayerMarketInstrumentDaySummaryV1(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        instrumentKind,
        openingCleanMark,
        closingCleanMark,
        finalBid,
        finalAsk,
        dailyActivityVolume,
        frozenDailyPlayerBudget,
        dailyPlayerConsumed,
        fillSequence,
        closingDayStateHash,
        closingTickCursor,
        closingTickConsumed,
        remainingSyntheticLiquidity,
        participantCoverageHash,
        finalSnapshotHash,
        finalBaseSnapshotHash,
        firstImpactStateHash,
        finalImpactStateHash,
        firstBasePreviousHash,
        firstParticipantPreviousLiquidityHash);
  }

  /**
   * 返回 schema 版本。
   *
   * @return 固定的 schema 版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回规范编码版本。
   *
   * @return 固定的编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回品种标识。
   *
   * @return 品种 ID
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回品种类型。
   *
   * @return 股票或指数类型
   */
  public InstrumentKind instrumentKind() {
    return instrumentKind;
  }

  /**
   * 返回开盘干净标记。
   *
   * @return 正价格
   */
  public Price openingCleanMark() {
    return openingCleanMark;
  }

  /**
   * 返回收盘干净标记。
   *
   * @return 正价格
   */
  public Price closingCleanMark() {
    return closingCleanMark;
  }

  /**
   * 返回最终买价。
   *
   * @return 正价格
   */
  public Price finalBid() {
    return finalBid;
  }

  /**
   * 返回最终卖价。
   *
   * @return 正价格
   */
  public Price finalAsk() {
    return finalAsk;
  }

  /**
   * 返回合成日活跃度。
   *
   * @return 非负数量
   */
  public Quantity dailyActivityVolume() {
    return dailyActivityVolume;
  }

  /**
   * 返回冻结的日玩家预算。
   *
   * @return 非负数量
   */
  public Quantity frozenDailyPlayerBudget() {
    return frozenDailyPlayerBudget;
  }

  /**
   * 返回已消耗的玩家预算。
   *
   * @return 无玩家回放时为零
   */
  public Quantity dailyPlayerConsumed() {
    return dailyPlayerConsumed;
  }

  /**
   * 返回已提交的成交序列。
   *
   * @return 无玩家回放时为零
   */
  public long fillSequence() {
    return fillSequence;
  }

  /**
   * 返回最终 tick 的 LiquidityDayState 哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String closingDayStateHash() {
    return closingDayStateHash;
  }

  /**
   * 返回最终的日状态 tick 游标。
   *
   * @return 下一个未处理 tick 游标
   */
  public long closingTickCursor() {
    return closingTickCursor;
  }

  /**
   * 返回最终的每 tick 已消耗数量。
   *
   * @return 不可修改的数量列表
   */
  public List<Quantity> closingTickConsumed() {
    return Collections.unmodifiableList(new ArrayList<Quantity>(closingTickConsumed));
  }

  /**
   * 返回事件后剩余的合成流动性。
   *
   * @return 非负数量
   */
  public Quantity remainingSyntheticLiquidity() {
    return remainingSyntheticLiquidity;
  }

  /**
   * 返回最终的参与者覆盖哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String participantCoverageHash() {
    return participantCoverageHash;
  }

  /**
   * 返回最终快照哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String finalSnapshotHash() {
    return finalSnapshotHash;
  }

  /**
   * 返回最终的市场基础快照哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String finalBaseSnapshotHash() {
    return finalBaseSnapshotHash;
  }

  /**
   * 返回首个 tick 之前的冲击状态哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String firstImpactStateHash() {
    return firstImpactStateHash;
  }

  /**
   * 返回最终的冲击状态哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String finalImpactStateHash() {
    return finalImpactStateHash;
  }

  /**
   * 返回当日首个基础引用。
   *
   * @return 上一个基础哈希或创世值
   */
  public String firstBasePreviousHash() {
    return firstBasePreviousHash;
  }

  /**
   * 返回首个参与者的上一个流动性引用。
   *
   * @return 上一个哈希或创世值
   */
  public String firstParticipantPreviousLiquidityHash() {
    return firstParticipantPreviousLiquidityHash;
  }

  /**
   * 返回派生的汇总哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String summaryHash() {
    return summaryHash;
  }

  List<Quantity> rawClosingTickConsumed() {
    return closingTickConsumed;
  }

  private static List<Quantity> immutableQuantities(List<Quantity> values, String label) {
    Objects.requireNonNull(values, label);
    List<Quantity> copied = new ArrayList<Quantity>(values.size());
    for (Quantity value : values) {
      copied.add(Objects.requireNonNull(value, label + " element"));
    }
    return Collections.unmodifiableList(copied);
  }
}
