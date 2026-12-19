// 参与者日累计请求契约：聚合一个完整交易日的有序 tick 条目，恰好一次产出日级结果。
// 不变量：schema 与编码版本固定为一；条目非空且按 tick 从零连续递增；开盘状态与策略的模型版本、策略哈希必须一致；条目的标的、日、代次须与开盘状态闭合。
// 失败语义：构造期校验失败抛出 IllegalArgumentException 或 NullPointerException，不产生半构造对象；请求哈希为小写
// SHA-256，双重检查锁缓存，重复计算结果确定一致。

package org.sectorbourse.contracts.participant;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.market.MarketSchemaVersions;

/** 不可变请求，用于恰好一次地聚合一个完整的参与者交易日。 */
public final class ParticipantDayAccumulationRequestV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final ParticipantFlowStateV1 openingState;
  private final ParticipantFlowPolicyV1 policy;
  private final List<ParticipantDayAccumulationEntryV1> entries;
  private volatile String requestHash;

  private ParticipantDayAccumulationRequestV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      ParticipantFlowStateV1 openingState,
      ParticipantFlowPolicyV1 policy,
      List<ParticipantDayAccumulationEntryV1> entries) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.openingState = Objects.requireNonNull(openingState, "openingState");
    this.policy = Objects.requireNonNull(policy, "policy");
    this.entries = immutableEntries(entries);
    validateRelations();
  }

  /**
   * 创建一个经过校验的完整日累计请求。
   *
   * @param schemaVersion schema 版本，固定为一
   * @param canonicalEncodingVersion 规范编码版本，固定为一
   * @param openingState 在日开盘时冻结的策略状态
   * @param policy 参与者流策略
   * @param entries 每个 tick 的有序观察/事件条目
   * @return 带有派生哈希的不可变请求
   * @throws NullPointerException 如果参数或元素为 {@code null}
   * @throws IllegalArgumentException 如果条目为空、无序或跨日
   */
  public static ParticipantDayAccumulationRequestV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      ParticipantFlowStateV1 openingState,
      ParticipantFlowPolicyV1 policy,
      List<ParticipantDayAccumulationEntryV1> entries) {
    return new ParticipantDayAccumulationRequestV1(
        schemaVersion, canonicalEncodingVersion, openingState, policy, entries);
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
   * 返回开盘策略状态。
   *
   * @return 日开盘状态
   */
  public ParticipantFlowStateV1 openingState() {
    return openingState;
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
   * 返回不可变的有序日条目。
   *
   * @return 不可修改的条目列表
   */
  public List<ParticipantDayAccumulationEntryV1> entries() {
    return Collections.unmodifiableList(new ArrayList<ParticipantDayAccumulationEntryV1>(entries));
  }

  /**
   * 返回派生的请求哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String requestHash() {
    String value = requestHash;
    if (value == null) {
      synchronized (this) {
        value = requestHash;
        if (value == null) {
          value = CanonicalParticipantHash.dayRequest(this);
          requestHash = value;
        }
      }
    }
    return value;
  }

  List<ParticipantDayAccumulationEntryV1> rawEntries() {
    return entries;
  }

  private void validateRelations() {
    if (!openingState.participantModelVersion().equals(policy.modelVersion())
        || !openingState.lastPolicyHash().equals(policy.policyHash())) {
      throw new IllegalArgumentException("opening state and policy must match");
    }
    for (int index = 0; index < entries.size(); index++) {
      ParticipantTickObservationV1 observation = entries.get(index).observation();
      if (!observation.instrumentId().equals(openingState.instrumentId())
          || observation.dayId() != openingState.dayId()
          || !observation.generationId().equals(openingState.sourceGeneration())
          || observation.tick() != (long) index) {
        throw new IllegalArgumentException(
            "day entries must cover consecutive ticks for the opening state");
      }
    }
  }

  private static List<ParticipantDayAccumulationEntryV1> immutableEntries(
      List<ParticipantDayAccumulationEntryV1> values) {
    Objects.requireNonNull(values, "entries");
    if (values.isEmpty()) {
      throw new IllegalArgumentException("entries must not be empty");
    }
    List<ParticipantDayAccumulationEntryV1> copied =
        new ArrayList<ParticipantDayAccumulationEntryV1>(values.size());
    for (ParticipantDayAccumulationEntryV1 value : values) {
      copied.add(Objects.requireNonNull(value, "entry"));
    }
    return Collections.unmodifiableList(copied);
  }
}
