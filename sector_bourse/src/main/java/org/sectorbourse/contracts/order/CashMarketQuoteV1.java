// 不可变的已提交行情报价，含品种可用性围栏与行情快照哈希。
// 关键字段：品种 id、非负 tick、品种状态与可用性、参考价与可执行价、行情基础快照 SHA-256、基础/有效点差（非负）、可选的最终快照版本与哈希。
// 不变量：点差非负、快照版本非负、哈希为小写 SHA-256；构造时全部校验。
// 风险：成交执行会用此报价重算限价/止损保护，哈希或 tick 与提案不一致时提案被拒。

package org.sectorbourse.contracts.order;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;

/**
 * 不可变的已提交行情报价与品种可用性围栏。
 *
 * <p>报价由应用边界提供，不能由客户端命令选择。
 */
public final class CashMarketQuoteV1 {
  /** 品种标识。 */
  private final String instrumentId;

  /** 报价 tick。 */
  private final long tick;

  /** 长期有效的品种状态。 */
  private final InstrumentStatus instrumentStatus;

  /** 当前执行可用性。 */
  private final InstrumentAvailability availability;

  /** 已校验的参考价。 */
  private final Price referencePrice;

  /** 与方向无关的可执行报价。 */
  private final Price executablePrice;

  /** 用于成交的已提交行情基础快照哈希。 */
  private final String marketBaseSnapshotHash;

  /** 来自同一行情快照的已提交基础点差。 */
  private final RateBps spreadBps;

  /** 来自同一行情快照的已提交有效点差。 */
  private final RateBps effectiveSpreadBps;

  /** 已提交的最终快照版本，当由执行源提供时。 */
  private final Long snapshotStateVersion;

  /** 已提交的最终快照哈希，当由执行源提供时。 */
  private final String snapshotHash;

  /** 同一行情快照的日基础活动量；零表示旧夹具没有提供。 */
  private final long baseVolumeAtOpenUnits;

  /** 同一行情快照的临时冲击上限。 */
  private final RateBps temporaryImpactCapBps;

  /** 同一行情快照的带符号玩家库存压力。 */
  private final RateBps inventoryPressureBps;

  /**
   * 创建一个不可变的执行报价。
   *
   * @param instrumentId 稳定的可见 ASCII 品种标识
   * @param tick 非负报价 tick
   * @param instrumentStatus 品种生命周期状态
   * @param availability 当前执行可用性
   * @param referencePrice 已校验的参考价
   * @param executablePrice 已校验的可执行价
   * @param marketBaseSnapshotHash 小写 SHA-256 行情基础哈希
   * @throws NullPointerException 当必需参数为 {@code null} 时
   * @throws IllegalArgumentException 当 tick 或品种标识无效时
   */
  public CashMarketQuoteV1(
      String instrumentId,
      long tick,
      InstrumentStatus instrumentStatus,
      InstrumentAvailability availability,
      Price referencePrice,
      Price executablePrice,
      String marketBaseSnapshotHash) {
    this(
        instrumentId,
        tick,
        instrumentStatus,
        availability,
        referencePrice,
        executablePrice,
        marketBaseSnapshotHash,
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        0L,
        null,
        0L,
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L));
  }

  /**
   * 创建一个不可变的执行报价，并携带其完整的已提交行情预映像。
   *
   * @param instrumentId 稳定的可见 ASCII 品种标识
   * @param tick 非负报价 tick
   * @param instrumentStatus 品种生命周期状态
   * @param availability 当前执行可用性
   * @param referencePrice 已校验的参考价
   * @param executablePrice 已校验的可执行价
   * @param marketBaseSnapshotHash 小写 SHA-256 行情基础哈希
   * @param spreadBps 已提交的基础点差
   * @param effectiveSpreadBps 已提交的有效点差
   * @param snapshotStateVersion 已提交的最终快照版本
   * @param snapshotHash 已提交的最终快照哈希
   * @throws NullPointerException 当必需参数为 {@code null} 时
   * @throws IllegalArgumentException 当 tick、价格、比率、标识或哈希无效时
   */
  public CashMarketQuoteV1(
      String instrumentId,
      long tick,
      InstrumentStatus instrumentStatus,
      InstrumentAvailability availability,
      Price referencePrice,
      Price executablePrice,
      String marketBaseSnapshotHash,
      RateBps spreadBps,
      RateBps effectiveSpreadBps,
      long snapshotStateVersion,
      String snapshotHash) {
    this(
        instrumentId,
        tick,
        instrumentStatus,
        availability,
        referencePrice,
        executablePrice,
        marketBaseSnapshotHash,
        spreadBps,
        effectiveSpreadBps,
        snapshotStateVersion,
        snapshotHash,
        0L,
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L));
  }

  /**
   * 创建携带订单冲击计算输入的完整执行报价。
   *
   * @param baseVolumeAtOpenUnits 非负日基础活动量
   * @param temporaryImpactCapBps 非负临时冲击上限
   * @param inventoryPressureBps 带符号玩家库存压力
   */
  public CashMarketQuoteV1(
      String instrumentId,
      long tick,
      InstrumentStatus instrumentStatus,
      InstrumentAvailability availability,
      Price referencePrice,
      Price executablePrice,
      String marketBaseSnapshotHash,
      RateBps spreadBps,
      RateBps effectiveSpreadBps,
      long snapshotStateVersion,
      String snapshotHash,
      long baseVolumeAtOpenUnits,
      RateBps temporaryImpactCapBps,
      RateBps inventoryPressureBps) {
    this.instrumentId = OrderContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    if (tick < 0L) {
      throw new IllegalArgumentException("tick must be non-negative");
    }
    this.tick = tick;
    this.instrumentStatus = Objects.requireNonNull(instrumentStatus, "instrumentStatus");
    this.availability = Objects.requireNonNull(availability, "availability");
    this.referencePrice = Objects.requireNonNull(referencePrice, "referencePrice");
    this.executablePrice = Objects.requireNonNull(executablePrice, "executablePrice");
    this.marketBaseSnapshotHash =
        OrderContractText.requireSha256(marketBaseSnapshotHash, "marketBaseSnapshotHash");
    this.spreadBps = Objects.requireNonNull(spreadBps, "spreadBps");
    this.effectiveSpreadBps = Objects.requireNonNull(effectiveSpreadBps, "effectiveSpreadBps");
    if (spreadBps.minorUnits() < 0L || effectiveSpreadBps.minorUnits() < 0L) {
      throw new IllegalArgumentException("quote spreads must be non-negative");
    }
    if (snapshotStateVersion < 0L) {
      throw new IllegalArgumentException("snapshotStateVersion must be non-negative");
    }
    this.snapshotStateVersion = Long.valueOf(snapshotStateVersion);
    this.snapshotHash =
        snapshotHash == null ? null : OrderContractText.requireSha256(snapshotHash, "snapshotHash");
    if (baseVolumeAtOpenUnits < 0L) {
      throw new IllegalArgumentException("baseVolumeAtOpenUnits must be non-negative");
    }
    this.baseVolumeAtOpenUnits = baseVolumeAtOpenUnits;
    this.temporaryImpactCapBps =
        Objects.requireNonNull(temporaryImpactCapBps, "temporaryImpactCapBps");
    if (temporaryImpactCapBps.minorUnits() < 0L) {
      throw new IllegalArgumentException("temporaryImpactCapBps must be non-negative");
    }
    this.inventoryPressureBps =
        Objects.requireNonNull(inventoryPressureBps, "inventoryPressureBps");
  }

  /**
   * 返回品种标识。
   *
   * @return 可见 ASCII 品种 id
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回报价 tick。
   *
   * @return 非负 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回品种状态。
   *
   * @return 生命周期状态
   */
  public InstrumentStatus instrumentStatus() {
    return instrumentStatus;
  }

  /**
   * 返回当前执行可用性。
   *
   * @return 可用性
   */
  public InstrumentAvailability availability() {
    return availability;
  }

  /**
   * 返回参考价。
   *
   * @return 正的参考价
   */
  public Price referencePrice() {
    return referencePrice;
  }

  /**
   * 返回可执行价。
   *
   * @return 正的可执行价
   */
  public Price executablePrice() {
    return executablePrice;
  }

  /**
   * 返回已提交的行情基础快照哈希。
   *
   * @return 小写 SHA-256 哈希
   */
  public String marketBaseSnapshotHash() {
    return marketBaseSnapshotHash;
  }

  /**
   * 返回已提交的基础点差。
   *
   * @return 非负点差
   */
  public RateBps spreadBps() {
    return spreadBps;
  }

  /**
   * 返回已提交的有效点差。
   *
   * @return 非负有效点差
   */
  public RateBps effectiveSpreadBps() {
    return effectiveSpreadBps;
  }

  /**
   * 返回可选的已提交最终快照版本。
   *
   * @return 可选的快照版本
   */
  public OptionalLong snapshotStateVersion() {
    return snapshotStateVersion == null
        ? OptionalLong.empty()
        : OptionalLong.of(snapshotStateVersion.longValue());
  }

  /**
   * 返回可选的已提交最终快照哈希。
   *
   * @return 可选的快照哈希
   */
  public Optional<String> snapshotHash() {
    return Optional.ofNullable(snapshotHash);
  }

  /** 返回同一快照的日基础活动量；零表示调用方未提供。 */
  public long baseVolumeAtOpenUnits() {
    return baseVolumeAtOpenUnits;
  }

  /** 返回同一快照的临时冲击上限。 */
  public RateBps temporaryImpactCapBps() {
    return temporaryImpactCapBps;
  }

  /** 返回同一快照的带符号玩家库存压力。 */
  public RateBps inventoryPressureBps() {
    return inventoryPressureBps;
  }
}
