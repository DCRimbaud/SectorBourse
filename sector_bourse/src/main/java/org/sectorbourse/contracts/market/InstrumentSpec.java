/*
 * 职责：承载 Rust ABI154 已校验并计算哈希的 Stage 2A 工具规格 DTO。
 * 边界：构造工厂只转交规范字段与哈希结果；映射工厂只保存 Rust 已校验字段。
 */

package org.sectorbourse.contracts.market;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import sxb.protocol.SxbMarketOrderRiskInstrumentSpecProjectionV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskRequestV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskResultV1T;

/** 不可变的 Stage 2A 工具规格，带有派生的规范哈希。 */
public final class InstrumentSpec {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String instrumentId;
  private final InstrumentKind kind;
  private final String code;
  private final Quantity lotSizeUnits;
  private final Price tickSize;
  private final OptionalLong expiryDay;
  private final SettlementMode settlementMode;
  private final String marginPolicyId;
  private final String liquidityPolicyId;
  private final String displayNameKey;
  private final InstrumentStatus status;
  private final Optional<String> terminationPolicyId;
  private final String instrumentSpecHash;

  private InstrumentSpec(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      InstrumentKind kind,
      String code,
      Quantity lotSizeUnits,
      Price tickSize,
      OptionalLong expiryDay,
      SettlementMode settlementMode,
      String marginPolicyId,
      String liquidityPolicyId,
      String displayNameKey,
      InstrumentStatus status,
      Optional<String> terminationPolicyId,
      String instrumentSpecHash) {
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.kind = Objects.requireNonNull(kind, "kind");
    this.code = Objects.requireNonNull(code, "code");
    this.lotSizeUnits = Objects.requireNonNull(lotSizeUnits, "lotSizeUnits");
    this.tickSize = Objects.requireNonNull(tickSize, "tickSize");
    this.expiryDay = Objects.requireNonNull(expiryDay, "expiryDay");
    this.settlementMode = Objects.requireNonNull(settlementMode, "settlementMode");
    this.marginPolicyId = Objects.requireNonNull(marginPolicyId, "marginPolicyId");
    this.liquidityPolicyId = Objects.requireNonNull(liquidityPolicyId, "liquidityPolicyId");
    this.displayNameKey = Objects.requireNonNull(displayNameKey, "displayNameKey");
    this.status = Objects.requireNonNull(status, "status");
    this.terminationPolicyId = Objects.requireNonNull(terminationPolicyId, "terminationPolicyId");
    this.instrumentSpecHash = Objects.requireNonNull(instrumentSpecHash, "instrumentSpecHash");
  }

  /**
   * 创建一个经过校验的 Stage 2A 工具规格。
   *
   * @param schemaVersion schema 版本，固定为 1
   * @param canonicalEncodingVersion 规范编码版本，固定为 1
   * @param instrumentId 规范工具标识
   * @param kind Stage 2A 工具种类
   * @param code 规范的大写工具代码
   * @param lotSizeUnits 正的每手数量
   * @param tickSize 正的价格 tick
   * @param expiryDay 可选的到期日，在 Stage 2A 中必须为空
   * @param settlementMode Stage 2A 结算模式，必须为 {@code NONE}
   * @param marginPolicyId 稳定的保证金策略标识
   * @param liquidityPolicyId 稳定的流动性策略标识
   * @param displayNameKey 稳定的资源键，在 {@code sxb} 之后至少有三段
   * @param status Stage 2A 生命周期状态
   * @param terminationPolicyId 可选的终止策略标识
   * @return 带有派生哈希的不可变规格
   * @throws NullPointerException 如果必需参数或可选容器为 {@code null}
   * @throws IllegalArgumentException 如果某字段违反 Stage 2A schema
   */
  public static InstrumentSpec create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      InstrumentKind kind,
      String code,
      Quantity lotSizeUnits,
      Price tickSize,
      OptionalLong expiryDay,
      SettlementMode settlementMode,
      String marginPolicyId,
      String liquidityPolicyId,
      String displayNameKey,
      InstrumentStatus status,
      Optional<String> terminationPolicyId) {
    SxbOp154ProjectMarketOrderRiskRequestV1T request =
        MarketOrderRiskTransportV1.request("PROJECT_INSTRUMENT_SPEC");
    SxbMarketOrderRiskInstrumentSpecProjectionV1T input =
        new SxbMarketOrderRiskInstrumentSpecProjectionV1T();
    input.setSchemaVersion(schemaVersion);
    input.setCanonicalEncodingVersion(canonicalEncodingVersion);
    input.setInstrumentId(Objects.requireNonNull(instrumentId, "instrumentId"));
    input.setKind(Objects.requireNonNull(kind, "kind").name());
    input.setCode(Objects.requireNonNull(code, "code"));
    input.setLotSizeUnits(Objects.requireNonNull(lotSizeUnits, "lotSizeUnits").units());
    input.setTickSize(Objects.requireNonNull(tickSize, "tickSize").raw());
    Objects.requireNonNull(expiryDay, "expiryDay");
    input.setHasExpiryDay(expiryDay.isPresent());
    input.setExpiryDay(expiryDay.isPresent() ? expiryDay.getAsLong() : 0L);
    input.setSettlementMode(Objects.requireNonNull(settlementMode, "settlementMode").name());
    input.setMarginPolicyId(Objects.requireNonNull(marginPolicyId, "marginPolicyId"));
    input.setLiquidityPolicyId(Objects.requireNonNull(liquidityPolicyId, "liquidityPolicyId"));
    input.setDisplayNameKey(Objects.requireNonNull(displayNameKey, "displayNameKey"));
    input.setStatus(Objects.requireNonNull(status, "status").name());
    Objects.requireNonNull(terminationPolicyId, "terminationPolicyId");
    input.setTerminationPolicyId(terminationPolicyId.orElse(null));
    request.setInstrumentSpec(input);
    SxbOp154ProjectMarketOrderRiskResultV1T result = MarketOrderRiskTransportV1.project(request);
    return new InstrumentSpec(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        kind,
        code,
        lotSizeUnits,
        tickSize,
        expiryDay,
        settlementMode,
        marginPolicyId,
        liquidityPolicyId,
        displayNameKey,
        status,
        terminationPolicyId,
        Objects.requireNonNull(result.getProjectedHash(), "instrumentSpecHash"));
  }

  /**
   * 使用 Rust 产出的规范字段重建工具规格，不重新计算规格哈希。
   *
   * @return 通过 Stage 2A schema 校验的不可变规格
   */
  public static InstrumentSpec fromCanonicalFields(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      InstrumentKind kind,
      String code,
      Quantity lotSizeUnits,
      Price tickSize,
      OptionalLong expiryDay,
      SettlementMode settlementMode,
      String marginPolicyId,
      String liquidityPolicyId,
      String displayNameKey,
      InstrumentStatus status,
      Optional<String> terminationPolicyId,
      String instrumentSpecHash) {
    return new InstrumentSpec(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        kind,
        code,
        lotSizeUnits,
        tickSize,
        expiryDay,
        settlementMode,
        marginPolicyId,
        liquidityPolicyId,
        displayNameKey,
        status,
        terminationPolicyId,
        instrumentSpecHash);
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
   * 返回规范工具标识。
   *
   * @return 工具标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回工具种类。
   *
   * @return Stage 2A 工具种类
   */
  public InstrumentKind kind() {
    return kind;
  }

  /**
   * 返回规范工具代码。
   *
   * @return 大写工具代码
   */
  public String code() {
    return code;
  }

  /**
   * 返回正的每手数量。
   *
   * @return 不可变的每手数量
   */
  public Quantity lotSizeUnits() {
    return lotSizeUnits;
  }

  /**
   * 返回正的 tick 大小。
   *
   * @return 不可变的 tick 大小
   */
  public Price tickSize() {
    return tickSize;
  }

  /**
   * 返回可选的到期日。
   *
   * @return 在 Stage 2A 中为空
   */
  public OptionalLong expiryDay() {
    return expiryDay;
  }

  /**
   * 返回结算模式。
   *
   * @return Stage 2A 结算模式
   */
  public SettlementMode settlementMode() {
    return settlementMode;
  }

  /**
   * 返回保证金策略标识。
   *
   * @return 稳定的保证金策略 ID
   */
  public String marginPolicyId() {
    return marginPolicyId;
  }

  /**
   * 返回流动性策略标识。
   *
   * @return 稳定的流动性策略 ID
   */
  public String liquidityPolicyId() {
    return liquidityPolicyId;
  }

  /**
   * 返回稳定的显示名称资源键。
   *
   * @return 规范资源键
   */
  public String displayNameKey() {
    return displayNameKey;
  }

  /**
   * 返回生命周期状态。
   *
   * @return Stage 2A 生命周期状态
   */
  public InstrumentStatus status() {
    return status;
  }

  /**
   * 返回可选的终止策略标识。
   *
   * @return 可选的稳定终止策略 ID
   */
  public Optional<String> terminationPolicyId() {
    return terminationPolicyId;
  }

  /**
   * 返回派生的规范规格哈希。
   *
   * @return 小写的 SHA-256 值
   */
  public String instrumentSpecHash() {
    return instrumentSpecHash;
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
    if (!(other instanceof InstrumentSpec)) {
      return false;
    }
    InstrumentSpec that = (InstrumentSpec) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && instrumentId.equals(that.instrumentId)
        && kind == that.kind
        && code.equals(that.code)
        && lotSizeUnits.equals(that.lotSizeUnits)
        && tickSize.equals(that.tickSize)
        && expiryDay.equals(that.expiryDay)
        && settlementMode == that.settlementMode
        && marginPolicyId.equals(that.marginPolicyId)
        && liquidityPolicyId.equals(that.liquidityPolicyId)
        && displayNameKey.equals(that.displayNameKey)
        && status == that.status
        && terminationPolicyId.equals(that.terminationPolicyId);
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
        kind,
        code,
        lotSizeUnits,
        tickSize,
        expiryDay,
        settlementMode,
        marginPolicyId,
        liquidityPolicyId,
        displayNameKey,
        status,
        terminationPolicyId);
  }
}
