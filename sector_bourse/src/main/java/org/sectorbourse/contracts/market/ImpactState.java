/*
 * 职责：承载 Rust ABI154 已校验并派生哈希的规范市场冲击状态 DTO。
 * 边界：Java 只保存不可变字段，冲击上限、成对证据与哈希均由 Rust 单源负责。
 */

package org.sectorbourse.contracts.market;

import java.util.Objects;
import java.util.Optional;
import sxb.protocol.SxbMarketOrderRiskImpactStateProjectionV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskRequestV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskResultV1T;

/** 不可变的规范市场冲击状态。 */
public final class ImpactState {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String instrumentId;
  private final RateBps permanentImpact;
  private final RateBps permanentImpactCapBps;
  private final RateBps inventoryPressureBps;
  private final RateBps inventoryPressureCapBps;
  private final Optional<String> lastPressureInputHash;
  private final Optional<String> lastPressureFillId;
  private final long lastDecayTick;
  private final long lastFillSeq;
  private final String mathAlgorithmVersion;
  private final long stateVersion;
  private final String impactStateHash;

  private ImpactState(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      RateBps permanentImpact,
      RateBps permanentImpactCapBps,
      RateBps inventoryPressureBps,
      RateBps inventoryPressureCapBps,
      Optional<String> lastPressureInputHash,
      Optional<String> lastPressureFillId,
      long lastDecayTick,
      long lastFillSeq,
      String mathAlgorithmVersion,
      long stateVersion,
      String impactStateHash) {
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.permanentImpact = Objects.requireNonNull(permanentImpact, "permanentImpact");
    this.permanentImpactCapBps =
        Objects.requireNonNull(permanentImpactCapBps, "permanentImpactCapBps");
    this.inventoryPressureBps =
        Objects.requireNonNull(inventoryPressureBps, "inventoryPressureBps");
    this.inventoryPressureCapBps =
        Objects.requireNonNull(inventoryPressureCapBps, "inventoryPressureCapBps");
    this.lastPressureInputHash =
        Objects.requireNonNull(lastPressureInputHash, "lastPressureInputHash");
    this.lastPressureFillId = Objects.requireNonNull(lastPressureFillId, "lastPressureFillId");
    this.lastDecayTick = lastDecayTick;
    this.lastFillSeq = lastFillSeq;
    this.mathAlgorithmVersion =
        Objects.requireNonNull(mathAlgorithmVersion, "mathAlgorithmVersion");
    this.stateVersion = stateVersion;
    this.impactStateHash = Objects.requireNonNull(impactStateHash, "impactStateHash");
  }

  /**
   * 创建经过校验的不可变冲击状态。
   *
   * @param schemaVersion schema 版本，固定为 1
   * @param canonicalEncodingVersion 规范编码版本，固定为 1
   * @param instrumentId 规范 instrument 标识
   * @param permanentImpact 带符号的永久冲击
   * @param permanentImpactCapBps 非负的永久冲击上限
   * @param inventoryPressureBps 带符号的库存压力
   * @param inventoryPressureCapBps 非负的库存压力上限
   * @param lastPressureInputHash 可选的非创世压力输入哈希
   * @param lastPressureFillId 可选的稳定压力成交标识
   * @param lastDecayTick 非负的上次衰减 tick
   * @param lastFillSeq 非负的上次成交序列号
   * @param mathAlgorithmVersion 冻结的稳定算法标识
   * @param stateVersion 非负的状态版本
   * @return 带有派生哈希的不可变冲击状态
   * @throws NullPointerException 当必需参数或可选容器为 {@code null} 时
   * @throws IllegalArgumentException 当某字段违反 schema 时
   */
  public static ImpactState create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      RateBps permanentImpact,
      RateBps permanentImpactCapBps,
      RateBps inventoryPressureBps,
      RateBps inventoryPressureCapBps,
      Optional<String> lastPressureInputHash,
      Optional<String> lastPressureFillId,
      long lastDecayTick,
      long lastFillSeq,
      String mathAlgorithmVersion,
      long stateVersion) {
    SxbOp154ProjectMarketOrderRiskRequestV1T request =
        MarketOrderRiskTransportV1.request("PROJECT_IMPACT_STATE");
    SxbMarketOrderRiskImpactStateProjectionV1T input =
        new SxbMarketOrderRiskImpactStateProjectionV1T();
    input.setSchemaVersion(schemaVersion);
    input.setCanonicalEncodingVersion(canonicalEncodingVersion);
    input.setInstrumentId(Objects.requireNonNull(instrumentId, "instrumentId"));
    input.setPermanentImpact(
        Objects.requireNonNull(permanentImpact, "permanentImpact").minorUnits());
    input.setPermanentImpactCapBps(
        Objects.requireNonNull(permanentImpactCapBps, "permanentImpactCapBps").minorUnits());
    input.setInventoryPressureBps(
        Objects.requireNonNull(inventoryPressureBps, "inventoryPressureBps").minorUnits());
    input.setInventoryPressureCapBps(
        Objects.requireNonNull(inventoryPressureCapBps, "inventoryPressureCapBps").minorUnits());
    Objects.requireNonNull(lastPressureInputHash, "lastPressureInputHash");
    input.setLastPressureInputHash(lastPressureInputHash.orElse(null));
    Objects.requireNonNull(lastPressureFillId, "lastPressureFillId");
    input.setLastPressureFillId(lastPressureFillId.orElse(null));
    input.setLastDecayTick(lastDecayTick);
    input.setLastFillSeq(lastFillSeq);
    input.setMathAlgorithmVersion(
        Objects.requireNonNull(mathAlgorithmVersion, "mathAlgorithmVersion"));
    input.setStateVersion(stateVersion);
    request.setImpactState(input);
    SxbOp154ProjectMarketOrderRiskResultV1T result = MarketOrderRiskTransportV1.project(request);
    return new ImpactState(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        permanentImpact,
        permanentImpactCapBps,
        inventoryPressureBps,
        inventoryPressureCapBps,
        lastPressureInputHash,
        lastPressureFillId,
        lastDecayTick,
        lastFillSeq,
        mathAlgorithmVersion,
        stateVersion,
        Objects.requireNonNull(result.getProjectedHash(), "impactStateHash"));
  }

  /** 映射 Rust 已校验并携带规范哈希的冲击状态字段。 */
  public static ImpactState fromAuthoritativeFields(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      RateBps permanentImpact,
      RateBps permanentImpactCapBps,
      RateBps inventoryPressureBps,
      RateBps inventoryPressureCapBps,
      Optional<String> lastPressureInputHash,
      Optional<String> lastPressureFillId,
      long lastDecayTick,
      long lastFillSeq,
      String mathAlgorithmVersion,
      long stateVersion,
      String impactStateHash) {
    return new ImpactState(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        permanentImpact,
        permanentImpactCapBps,
        inventoryPressureBps,
        inventoryPressureCapBps,
        lastPressureInputHash,
        lastPressureFillId,
        lastDecayTick,
        lastFillSeq,
        mathAlgorithmVersion,
        stateVersion,
        impactStateHash);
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
   * @return 固定的规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回规范 instrument 标识。
   *
   * @return instrument 标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回永久冲击。
   *
   * @return 带符号的永久冲击
   */
  public RateBps permanentImpact() {
    return permanentImpact;
  }

  /**
   * 返回永久冲击上限。
   *
   * @return 非负上限
   */
  public RateBps permanentImpactCapBps() {
    return permanentImpactCapBps;
  }

  /**
   * 返回库存压力。
   *
   * @return 带符号的库存压力
   */
  public RateBps inventoryPressureBps() {
    return inventoryPressureBps;
  }

  /**
   * 返回库存压力上限。
   *
   * @return 非负上限
   */
  public RateBps inventoryPressureCapBps() {
    return inventoryPressureCapBps;
  }

  /**
   * 返回可选的上次压力输入哈希。
   *
   * @return 可选的非创世哈希
   */
  public Optional<String> lastPressureInputHash() {
    return lastPressureInputHash;
  }

  /**
   * 返回可选的上次压力成交标识。
   *
   * @return 可选的稳定成交 ID
   */
  public Optional<String> lastPressureFillId() {
    return lastPressureFillId;
  }

  /**
   * 返回上次衰减 tick。
   *
   * @return 非负 tick
   */
  public long lastDecayTick() {
    return lastDecayTick;
  }

  /**
   * 返回上次成交序列号。
   *
   * @return 非负序列号
   */
  public long lastFillSeq() {
    return lastFillSeq;
  }

  /**
   * 返回冻结的数学标识。
   *
   * @return 稳定的算法版本
   */
  public String mathAlgorithmVersion() {
    return mathAlgorithmVersion;
  }

  /**
   * 返回状态版本。
   *
   * @return 非负的状态版本
   */
  public long stateVersion() {
    return stateVersion;
  }

  /**
   * 返回派生的规范冲击状态哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String impactStateHash() {
    return impactStateHash;
  }

  /**
   * 比较每一个规范字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof ImpactState)) {
      return false;
    }
    ImpactState that = (ImpactState) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && lastDecayTick == that.lastDecayTick
        && lastFillSeq == that.lastFillSeq
        && stateVersion == that.stateVersion
        && instrumentId.equals(that.instrumentId)
        && permanentImpact.equals(that.permanentImpact)
        && permanentImpactCapBps.equals(that.permanentImpactCapBps)
        && inventoryPressureBps.equals(that.inventoryPressureBps)
        && inventoryPressureCapBps.equals(that.inventoryPressureCapBps)
        && lastPressureInputHash.equals(that.lastPressureInputHash)
        && lastPressureFillId.equals(that.lastPressureFillId)
        && mathAlgorithmVersion.equals(that.mathAlgorithmVersion);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存中哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        permanentImpact,
        permanentImpactCapBps,
        inventoryPressureBps,
        inventoryPressureCapBps,
        lastPressureInputHash,
        lastPressureFillId,
        lastDecayTick,
        lastFillSeq,
        mathAlgorithmVersion,
        stateVersion);
  }
}
