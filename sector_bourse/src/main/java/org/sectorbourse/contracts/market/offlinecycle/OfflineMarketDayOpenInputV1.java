// 不可变的离线市场日开盘输入，聚合工具规范、身份投影、参与者开盘输入与开盘快照等夹具对象。
// 构造时校验版本、标识符与数值边界，并推导规范哈希；不校验跨对象身份或代际相等性。
// 任何必需引用为 null 或字段非法时创建失败。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentSpec;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.MarketBaseSnapshot;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.ParticipantOpenInput;

/**
 * 用于开启一个离线市场日的不可变完整夹具输入。
 *
 * <p>该输入保留后续协调器所需的实际 Stage 2A 对象和基础子对象。 规范哈希仅对每个子对象已验证的非创世对象哈希进行提交； 此类型不验证跨对象身份、生命周期、策略或代际相等性。
 */
public final class OfflineMarketDayOpenInputV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String runId;
  private final String generationId;
  private final long dayId;
  private final InstrumentSpec instrumentSpec;
  private final IssuerInstrumentIdentityProjectionV1 identityProjection;
  private final String requestedPolicyId;
  private final long requestedPolicyVersion;
  private final ParticipantOpenInput participantOpenInput;
  private final MarketBaseSnapshot openingBaseSnapshot;
  private final ImpactState openingImpactState;
  private final LiquidityDayState liquidityDayState;
  private final OfflineFixtureProvenanceV1 fixtureProvenance;
  private final NonGenesisHashRefV1 openInputHash;

  private OfflineMarketDayOpenInputV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String runId,
      String generationId,
      long dayId,
      InstrumentSpec instrumentSpec,
      IssuerInstrumentIdentityProjectionV1 identityProjection,
      String requestedPolicyId,
      long requestedPolicyVersion,
      ParticipantOpenInput participantOpenInput,
      MarketBaseSnapshot openingBaseSnapshot,
      ImpactState openingImpactState,
      LiquidityDayState liquidityDayState,
      OfflineFixtureProvenanceV1 fixtureProvenance) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requireNonNegative(dayId, "dayId");
    OfflineContractValidation.requireNonNegative(requestedPolicyVersion, "requestedPolicyVersion");

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.runId = OfflineContractValidation.requireStableId(runId, "runId");
    this.generationId = OfflineContractValidation.requireGenerationId(generationId, "generationId");
    this.dayId = dayId;
    this.instrumentSpec = Objects.requireNonNull(instrumentSpec, "instrumentSpec");
    this.identityProjection = Objects.requireNonNull(identityProjection, "identityProjection");
    this.requestedPolicyId =
        OfflineContractValidation.requireStableId(requestedPolicyId, "requestedPolicyId");
    this.requestedPolicyVersion = requestedPolicyVersion;
    this.participantOpenInput =
        Objects.requireNonNull(participantOpenInput, "participantOpenInput");
    this.openingBaseSnapshot = Objects.requireNonNull(openingBaseSnapshot, "openingBaseSnapshot");
    this.openingImpactState = Objects.requireNonNull(openingImpactState, "openingImpactState");
    this.liquidityDayState = Objects.requireNonNull(liquidityDayState, "liquidityDayState");
    this.fixtureProvenance = Objects.requireNonNull(fixtureProvenance, "fixtureProvenance");
    this.openInputHash = OfflineCanonicalHash.dayOpenInput(this);
  }

  /**
   * 创建经过验证的不可变日开盘输入并推导其规范哈希。
   *
   * @param schemaVersion 模式版本，固定为当前市场模式版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param runId 通用稳定离线运行标识符
   * @param generationId 精确十位数的代际标识符
   * @param dayId 非负市场日标识符
   * @param instrumentSpec Stage 2A 工具规范
   * @param identityProjection 只读的发行人、上市和工具投影
   * @param requestedPolicyId 通用稳定请求策略标识符
   * @param requestedPolicyVersion 非负请求策略版本
   * @param participantOpenInput 完整参与者开盘输入
   * @param openingBaseSnapshot 开盘市场基础快照
   * @param openingImpactState 开盘冲击状态
   * @param liquidityDayState 开盘流动性日状态
   * @param fixtureProvenance 非生产离线夹具来源
   * @return 带有推导规范哈希的不可变日开盘输入
   * @throws NullPointerException 如果必需引用为 {@code null}
   * @throws IllegalArgumentException 如果版本、标识符或数值字段无效
   */
  public static OfflineMarketDayOpenInputV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String runId,
      String generationId,
      long dayId,
      InstrumentSpec instrumentSpec,
      IssuerInstrumentIdentityProjectionV1 identityProjection,
      String requestedPolicyId,
      long requestedPolicyVersion,
      ParticipantOpenInput participantOpenInput,
      MarketBaseSnapshot openingBaseSnapshot,
      ImpactState openingImpactState,
      LiquidityDayState liquidityDayState,
      OfflineFixtureProvenanceV1 fixtureProvenance) {
    return new OfflineMarketDayOpenInputV1(
        schemaVersion,
        canonicalEncodingVersion,
        runId,
        generationId,
        dayId,
        instrumentSpec,
        identityProjection,
        requestedPolicyId,
        requestedPolicyVersion,
        participantOpenInput,
        openingBaseSnapshot,
        openingImpactState,
        liquidityDayState,
        fixtureProvenance);
  }

  /**
   * 返回模式版本。
   *
   * @return 当前市场模式版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回规范编码版本。
   *
   * @return 当前规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回稳定离线运行标识符。
   *
   * @return 通用稳定运行 ID
   */
  public String runId() {
    return runId;
  }

  /**
   * 返回代际标识符。
   *
   * @return 精确十位数的代际 ID
   */
  public String generationId() {
    return generationId;
  }

  /**
   * 返回市场日标识符。
   *
   * @return 非负日 ID
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回 Stage 2A 工具规范的防御性副本。
   *
   * @return 不可变工具规范
   */
  public InstrumentSpec instrumentSpec() {
    return InstrumentSpec.create(
        instrumentSpec.schemaVersion(),
        instrumentSpec.canonicalEncodingVersion(),
        instrumentSpec.instrumentId(),
        instrumentSpec.kind(),
        instrumentSpec.code(),
        instrumentSpec.lotSizeUnits(),
        instrumentSpec.tickSize(),
        instrumentSpec.expiryDay(),
        instrumentSpec.settlementMode(),
        instrumentSpec.marginPolicyId(),
        instrumentSpec.liquidityPolicyId(),
        instrumentSpec.displayNameKey(),
        instrumentSpec.status(),
        instrumentSpec.terminationPolicyId());
  }

  /**
   * 返回只读身份投影。
   *
   * @return 不可变身份投影
   */
  public IssuerInstrumentIdentityProjectionV1 identityProjection() {
    return identityProjection;
  }

  /**
   * 返回请求策略标识符。
   *
   * @return 通用稳定策略 ID
   */
  public String requestedPolicyId() {
    return requestedPolicyId;
  }

  /**
   * 返回请求策略版本。
   *
   * @return 非负策略版本
   */
  public long requestedPolicyVersion() {
    return requestedPolicyVersion;
  }

  /**
   * 返回参与者开盘输入。
   *
   * @return 不可变参与者开盘输入
   */
  public ParticipantOpenInput participantOpenInput() {
    return participantOpenInput;
  }

  /**
   * 返回开盘市场基础快照。
   *
   * @return 不可变开盘基础快照
   */
  public MarketBaseSnapshot openingBaseSnapshot() {
    return openingBaseSnapshot;
  }

  /**
   * 返回开盘冲击状态。
   *
   * @return 不可变开盘冲击状态
   */
  public ImpactState openingImpactState() {
    return openingImpactState;
  }

  /**
   * 返回开盘流动性日状态。
   *
   * @return 不可变开盘流动性日状态
   */
  public LiquidityDayState liquidityDayState() {
    return liquidityDayState;
  }

  /**
   * 返回非生产夹具来源。
   *
   * @return 不可变夹具来源
   */
  public OfflineFixtureProvenanceV1 fixtureProvenance() {
    return fixtureProvenance;
  }

  /**
   * 返回推导的规范日开盘输入哈希。
   *
   * @return 非创世规范输入哈希
   */
  public NonGenesisHashRefV1 openInputHash() {
    return openInputHash;
  }

  /**
   * 比较每个规范日开盘输入字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineMarketDayOpenInputV1)) {
      return false;
    }
    OfflineMarketDayOpenInputV1 that = (OfflineMarketDayOpenInputV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && dayId == that.dayId
        && requestedPolicyVersion == that.requestedPolicyVersion
        && runId.equals(that.runId)
        && generationId.equals(that.generationId)
        && instrumentSpec.equals(that.instrumentSpec)
        && identityProjection.equals(that.identityProjection)
        && requestedPolicyId.equals(that.requestedPolicyId)
        && participantOpenInput.equals(that.participantOpenInput)
        && openingBaseSnapshot.equals(that.openingBaseSnapshot)
        && openingImpactState.equals(that.openingImpactState)
        && liquidityDayState.equals(that.liquidityDayState)
        && fixtureProvenance.equals(that.fixtureProvenance)
        && openInputHash.value().equals(that.openInputHash.value());
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        canonicalEncodingVersion,
        runId,
        generationId,
        dayId,
        instrumentSpec,
        identityProjection,
        requestedPolicyId,
        requestedPolicyVersion,
        participantOpenInput,
        openingBaseSnapshot,
        openingImpactState,
        liquidityDayState,
        fixtureProvenance,
        openInputHash.value());
  }
}
