// 不可变的离线市场日开盘上下文，冻结当日开盘时选定的已验证子对象（品种规范、身份投影、开盘快照、冲击状态、tick 策略、fixture 来源等）。
// 构造时校验版本、非负 dayId/dayOpenRootSequence、稳定 runId 与十位开盘代 ID，并要求 openingInstrumentAvailability
// 与开盘基础快照中的可用性为同一实例。
// openContextHash 在构造时由 OfflineCanonicalHash.openContext 派生，之后不可变；equals/hashCode 覆盖全部规范字段含哈希值。
// 仅验证本地标识、边界与直接可用性投影，不证明各子对象属于同一候选 DAG。
// 访问器 instrumentSpec 返回重建副本以保持不可变性。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentSpec;
import org.sectorbourse.contracts.market.MarketBaseSnapshot;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.ParticipantOpenInput;

/**
 * 在一个离线市场日内为每个 tick 和收盘操作保留的不可变上下文。
 *
 * <p>该上下文存储当日开盘时选定的实际已验证子对象。它 验证本地标识、边界、必需引用以及直接可用性投影。它 并不证明每个子对象都属于同一个候选 DAG。
 */
public final class OfflineMarketOpenContextV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String runId;
  private final String openingGenerationId;
  private final long dayId;
  private final long dayOpenRootSequence;
  private final InstrumentSpec instrumentSpec;
  private final IssuerInstrumentIdentityProjectionV1 identityProjection;
  private final ParticipantOpenInput participantOpenInput;
  private final MarketBaseSnapshot openingBaseSnapshot;
  private final ImpactState openingImpactState;
  private final InstrumentAvailability openingInstrumentAvailability;
  private final OfflineTickPolicyV1 tickPolicy;
  private final OfflineFixtureProvenanceV1 fixtureProvenance;
  private final NonGenesisHashRefV1 openContextHash;

  private OfflineMarketOpenContextV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String runId,
      String openingGenerationId,
      long dayId,
      long dayOpenRootSequence,
      InstrumentSpec instrumentSpec,
      IssuerInstrumentIdentityProjectionV1 identityProjection,
      ParticipantOpenInput participantOpenInput,
      MarketBaseSnapshot openingBaseSnapshot,
      ImpactState openingImpactState,
      InstrumentAvailability openingInstrumentAvailability,
      OfflineTickPolicyV1 tickPolicy,
      OfflineFixtureProvenanceV1 fixtureProvenance) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requireNonNegative(dayId, "dayId");
    OfflineContractValidation.requireNonNegative(dayOpenRootSequence, "dayOpenRootSequence");

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.runId = OfflineContractValidation.requireStableId(runId, "runId");
    this.openingGenerationId =
        OfflineContractValidation.requireGenerationId(openingGenerationId, "openingGenerationId");
    this.dayId = dayId;
    this.dayOpenRootSequence = dayOpenRootSequence;
    this.instrumentSpec = Objects.requireNonNull(instrumentSpec, "instrumentSpec");
    this.identityProjection = Objects.requireNonNull(identityProjection, "identityProjection");
    this.participantOpenInput =
        Objects.requireNonNull(participantOpenInput, "participantOpenInput");
    this.openingBaseSnapshot = Objects.requireNonNull(openingBaseSnapshot, "openingBaseSnapshot");
    this.openingImpactState = Objects.requireNonNull(openingImpactState, "openingImpactState");
    this.openingInstrumentAvailability =
        Objects.requireNonNull(openingInstrumentAvailability, "openingInstrumentAvailability");
    if (openingInstrumentAvailability != openingBaseSnapshot.instrumentAvailability()) {
      throw new IllegalArgumentException(
          "openingInstrumentAvailability must equal openingBaseSnapshot.instrumentAvailability");
    }
    this.tickPolicy = Objects.requireNonNull(tickPolicy, "tickPolicy");
    this.fixtureProvenance = Objects.requireNonNull(fixtureProvenance, "fixtureProvenance");
    this.openContextHash = OfflineCanonicalHash.openContext(this);
  }

  /**
   * 创建已验证的不可变开盘上下文并派生其规范哈希。
   *
   * @param schemaVersion schema 版本，固定为当前市场 schema 版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param runId 通用稳定离线运行标识符
   * @param openingGenerationId 精确的十位开盘代标识符
   * @param dayId 非负市场日标识符
   * @param dayOpenRootSequence 当日开盘时的非负根序列
   * @param instrumentSpec 不可变的 Stage 2A 品种规范
   * @param identityProjection 不可变的发行人、上市和品种投影
   * @param participantOpenInput 不可变的参与者开盘输入
   * @param openingBaseSnapshot 不可变的开盘市场基础快照
   * @param openingImpactState 不可变的开盘冲击状态
   * @param openingInstrumentAvailability 从开盘基础快照冻结的可用性
   * @param tickPolicy 为完整市场日保留的不可变 tick 策略
   * @param fixtureProvenance 非生产环境离线测试数据来源
   * @return 带有派生规范哈希的不可变开盘上下文
   * @throws NullPointerException 如果必需引用为 {@code null}
   * @throws IllegalArgumentException 如果边界、标识符、版本或可用性无效
   */
  public static OfflineMarketOpenContextV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String runId,
      String openingGenerationId,
      long dayId,
      long dayOpenRootSequence,
      InstrumentSpec instrumentSpec,
      IssuerInstrumentIdentityProjectionV1 identityProjection,
      ParticipantOpenInput participantOpenInput,
      MarketBaseSnapshot openingBaseSnapshot,
      ImpactState openingImpactState,
      InstrumentAvailability openingInstrumentAvailability,
      OfflineTickPolicyV1 tickPolicy,
      OfflineFixtureProvenanceV1 fixtureProvenance) {
    return new OfflineMarketOpenContextV1(
        schemaVersion,
        canonicalEncodingVersion,
        runId,
        openingGenerationId,
        dayId,
        dayOpenRootSequence,
        instrumentSpec,
        identityProjection,
        participantOpenInput,
        openingBaseSnapshot,
        openingImpactState,
        openingInstrumentAvailability,
        tickPolicy,
        fixtureProvenance);
  }

  /**
   * 返回 schema 版本。
   *
   * @return 当前市场 schema 版本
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
   * 返回开盘代标识符。
   *
   * @return 精确的十位代 ID
   */
  public String openingGenerationId() {
    return openingGenerationId;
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
   * 返回当日开盘时的根序列。
   *
   * @return 非负开盘根序列
   */
  public long dayOpenRootSequence() {
    return dayOpenRootSequence;
  }

  /**
   * 返回冻结的品种规范。
   *
   * @return 不可变的 Stage 2A 品种规范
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
   * 返回冻结的发行人和上市投影。
   *
   * @return 不可变的标识投影
   */
  public IssuerInstrumentIdentityProjectionV1 identityProjection() {
    return identityProjection;
  }

  /**
   * 返回冻结的参与者开盘输入。
   *
   * @return 不可变的参与者开盘输入
   */
  public ParticipantOpenInput participantOpenInput() {
    return participantOpenInput;
  }

  /**
   * 返回开盘市场基础快照。
   *
   * @return 不可变的开盘基础快照
   */
  public MarketBaseSnapshot openingBaseSnapshot() {
    return openingBaseSnapshot;
  }

  /**
   * 返回开盘冲击状态。
   *
   * @return 不可变的开盘冲击状态
   */
  public ImpactState openingImpactState() {
    return openingImpactState;
  }

  /**
   * 返回从开盘基础快照冻结的可用性。
   *
   * @return 开盘品种可用性
   */
  public InstrumentAvailability openingInstrumentAvailability() {
    return openingInstrumentAvailability;
  }

  /**
   * 返回为完整市场日保留的 tick 策略。
   *
   * @return 不可变的 tick 策略
   */
  public OfflineTickPolicyV1 tickPolicy() {
    return tickPolicy;
  }

  /**
   * 返回非生产环境测试数据来源。
   *
   * @return 不可变的测试数据来源
   */
  public OfflineFixtureProvenanceV1 fixtureProvenance() {
    return fixtureProvenance;
  }

  /**
   * 返回派生的规范开盘上下文哈希。
   *
   * @return 非创世的规范上下文哈希
   */
  public NonGenesisHashRefV1 openContextHash() {
    return openContextHash;
  }

  /**
   * 比较每个规范开盘上下文字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineMarketOpenContextV1)) {
      return false;
    }
    OfflineMarketOpenContextV1 that = (OfflineMarketOpenContextV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && dayId == that.dayId
        && dayOpenRootSequence == that.dayOpenRootSequence
        && runId.equals(that.runId)
        && openingGenerationId.equals(that.openingGenerationId)
        && instrumentSpec.equals(that.instrumentSpec)
        && identityProjection.equals(that.identityProjection)
        && participantOpenInput.equals(that.participantOpenInput)
        && openingBaseSnapshot.equals(that.openingBaseSnapshot)
        && openingImpactState.equals(that.openingImpactState)
        && openingInstrumentAvailability == that.openingInstrumentAvailability
        && tickPolicy.equals(that.tickPolicy)
        && fixtureProvenance.equals(that.fixtureProvenance)
        && openContextHash.value().equals(that.openContextHash.value());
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
        openingGenerationId,
        dayId,
        dayOpenRootSequence,
        instrumentSpec,
        identityProjection,
        participantOpenInput,
        openingBaseSnapshot,
        openingImpactState,
        openingInstrumentAvailability,
        tickPolicy,
        fixtureProvenance,
        openContextHash.value());
  }
}
