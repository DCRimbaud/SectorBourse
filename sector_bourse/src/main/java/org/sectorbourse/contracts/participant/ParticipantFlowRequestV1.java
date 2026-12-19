// 参与者流请求契约：驱动单 tick 确定性聚合的不可变输入集合。
// 不变量：开市输入、状态与策略的标的、日、代次、模型版本、策略哈希互相闭合；可选事件须匹配标的、日与 tick；基础快照与任务集哈希禁止为创世值。
// 失败语义：身份不闭合或哈希引用非法在构造期抛出异常；tick 非负，合成活动数量非空，保证下游聚合可复现。

package org.sectorbourse.contracts.participant;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;

/** 不可变的请求，用于一次确定性的聚合参与者 tick 投影。 */
public final class ParticipantFlowRequestV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String tickInputId;
  private final ParticipantOpenInput openInput;
  private final ParticipantFlowStateV1 state;
  private final ParticipantFlowPolicyV1 policy;
  private final Optional<ParticipantEventInputV1> eventInput;
  private final String marketBaseSnapshotHash;
  private final String previousLiquiditySnapshotHash;
  private final String taskSetHash;
  private final Quantity syntheticActivityUnits;
  private final long tick;

  private ParticipantFlowRequestV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String tickInputId,
      ParticipantOpenInput openInput,
      ParticipantFlowStateV1 state,
      ParticipantFlowPolicyV1 policy,
      Optional<ParticipantEventInputV1> eventInput,
      String marketBaseSnapshotHash,
      String previousLiquiditySnapshotHash,
      String taskSetHash,
      Quantity syntheticActivityUnits,
      long tick) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    ParticipantContractText.requireNonNegative(tick, "tick");
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.tickInputId = ParticipantContractText.requireStableId(tickInputId, "tickInputId");
    this.openInput = Objects.requireNonNull(openInput, "openInput");
    this.state = Objects.requireNonNull(state, "state");
    this.policy = Objects.requireNonNull(policy, "policy");
    this.eventInput = Objects.requireNonNull(eventInput, "eventInput");
    this.marketBaseSnapshotHash =
        ParticipantContractText.requireHashRef(marketBaseSnapshotHash, "marketBaseSnapshotHash");
    if (org.sectorbourse.contracts.market.MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH.equals(
        this.marketBaseSnapshotHash)) {
      throw new IllegalArgumentException("marketBaseSnapshotHash must not be genesis");
    }
    this.previousLiquiditySnapshotHash =
        ParticipantContractText.requireHashRef(
            previousLiquiditySnapshotHash, "previousLiquiditySnapshotHash");
    this.taskSetHash = requireNonGenesisHash(taskSetHash, "taskSetHash");
    this.syntheticActivityUnits =
        Objects.requireNonNull(syntheticActivityUnits, "syntheticActivityUnits");
    this.tick = tick;
    validateRelations();
  }

  /**
   * 创建一个经过校验的参与者流请求。
   *
   * @param schemaVersion schema 版本，固定为 1
   * @param canonicalEncodingVersion 规范编码版本，固定为 1
   * @param tickInputId 稳定的 tick 输入标识
   * @param openInput 冻结的开市参与者输入
   * @param state 当前聚合策略状态
   * @param policy 当前参与者流策略
   * @param eventInput 可选的精确 tick 事件
   * @param marketBaseSnapshotHash 非创世的基础快照哈希
   * @param previousLiquiditySnapshotHash 上一个最终快照哈希或创世
   * @param taskSetHash 非创世的任务集哈希
   * @param syntheticActivityUnits 用于策略比率的非负每日合成活动
   * @param tick 非负 tick
   * @return 带有派生哈希的不可变请求
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识或关系无效
   */
  public static ParticipantFlowRequestV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String tickInputId,
      ParticipantOpenInput openInput,
      ParticipantFlowStateV1 state,
      ParticipantFlowPolicyV1 policy,
      Optional<ParticipantEventInputV1> eventInput,
      String marketBaseSnapshotHash,
      String previousLiquiditySnapshotHash,
      String taskSetHash,
      Quantity syntheticActivityUnits,
      long tick) {
    return new ParticipantFlowRequestV1(
        schemaVersion,
        canonicalEncodingVersion,
        tickInputId,
        openInput,
        state,
        policy,
        eventInput,
        marketBaseSnapshotHash,
        previousLiquiditySnapshotHash,
        taskSetHash,
        syntheticActivityUnits,
        tick);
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
   * 返回稳定的 tick 输入标识。
   *
   * @return 稳定 ID
   */
  public String tickInputId() {
    return tickInputId;
  }

  /**
   * 返回冻结的开市输入。
   *
   * @return 参与者开市输入
   */
  public ParticipantOpenInput openInput() {
    return openInput;
  }

  /**
   * 返回当前参与者状态。
   *
   * @return 聚合策略状态
   */
  public ParticipantFlowStateV1 state() {
    return state;
  }

  /**
   * 返回参与者流策略。
   *
   * @return 带版本的策略
   */
  public ParticipantFlowPolicyV1 policy() {
    return policy;
  }

  /**
   * 返回可选的精确 tick 事件。
   *
   * @return 可选的事件输入
   */
  public Optional<ParticipantEventInputV1> eventInput() {
    return eventInput;
  }

  /**
   * 返回源基础哈希。
   *
   * @return 非创世的基础哈希
   */
  public String marketBaseSnapshotHash() {
    return marketBaseSnapshotHash;
  }

  /**
   * 返回上一个最终流动性哈希。
   *
   * @return 上一个哈希或创世
   */
  public String previousLiquiditySnapshotHash() {
    return previousLiquiditySnapshotHash;
  }

  /**
   * 返回任务集哈希。
   *
   * @return 非创世的任务集哈希
   */
  public String taskSetHash() {
    return taskSetHash;
  }

  /**
   * 返回用于策略比率的每日合成活动。
   *
   * @return 非负的合成活动数量
   */
  public Quantity syntheticActivityUnits() {
    return syntheticActivityUnits;
  }

  /**
   * 返回 tick。
   *
   * @return 非负 tick
   */
  public long tick() {
    return tick;
  }

  private void validateRelations() {
    if (!openInput.instrumentId().equals(state.instrumentId())
        || openInput.dayId() != state.dayId()
        || !openInput.generationId().equals(state.sourceGeneration())
        || !policy.modelVersion().equals(state.participantModelVersion())
        || !policy.policyHash().equals(state.lastPolicyHash())) {
      throw new IllegalArgumentException("open input, state, and policy identities must match");
    }
    if (eventInput.isPresent()) {
      ParticipantEventInputV1 event = eventInput.get();
      if (!event.instrumentId().equals(openInput.instrumentId())
          || event.dayId() != openInput.dayId()
          || event.tick() != tick) {
        throw new IllegalArgumentException("event input must match instrument, day, and tick");
      }
    }
  }

  private static String requireNonGenesisHash(String value, String label) {
    String checked = ParticipantContractText.requireHashRef(value, label);
    if (org.sectorbourse.contracts.market.MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH.equals(
        checked)) {
      throw new IllegalArgumentException(label + " must not be genesis");
    }
    return checked;
  }
}
