// 日终累计的不可变有序条目，绑定单个 tick 的参与者观测与可选同 tick 事件。
// 不变量：事件若存在，其品种、dayId、tick 必须与观测完全一致，构造时强制校验。
// entryHash 采用双重检查锁惰性计算并缓存于 volatile 字段，结果确定且只算一次。
// 失败语义：事件与观测 tick 不匹配时构造即抛出 IllegalArgumentException。

package org.sectorbourse.contracts.participant;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.MarketSchemaVersions;

/** 不可变的有序日终条目，对应单个参与者的 tick 观测与事件。 */
public final class ParticipantDayAccumulationEntryV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final ParticipantTickObservationV1 observation;
  private final Optional<ParticipantEventInputV1> eventInput;
  private volatile String entryHash;

  private ParticipantDayAccumulationEntryV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      ParticipantTickObservationV1 observation,
      Optional<ParticipantEventInputV1> eventInput) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.observation = Objects.requireNonNull(observation, "observation");
    this.eventInput = Objects.requireNonNull(eventInput, "eventInput");
    validateRelations();
  }

  /**
   * 创建一条经过校验的日终累计条目。
   *
   * @param schemaVersion schema 版本，固定为 1
   * @param canonicalEncodingVersion 规范编码版本，固定为 1
   * @param observation 精确 tick 的参与者观测
   * @param eventInput 在同一 tick 上应用的可选事件
   * @return 带有派生哈希的不可变条目
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果事件与观测不匹配
   */
  public static ParticipantDayAccumulationEntryV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      ParticipantTickObservationV1 observation,
      Optional<ParticipantEventInputV1> eventInput) {
    return new ParticipantDayAccumulationEntryV1(
        schemaVersion, canonicalEncodingVersion, observation, eventInput);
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
   * 返回 tick 观测。
   *
   * @return 参与者观测
   */
  public ParticipantTickObservationV1 observation() {
    return observation;
  }

  /**
   * 返回可选的同 tick 事件。
   *
   * @return 可选的事件输入
   */
  public Optional<ParticipantEventInputV1> eventInput() {
    return eventInput;
  }

  /**
   * 返回派生的条目哈希。
   *
   * @return 小写的 SHA-256 值
   */
  public String entryHash() {
    String value = entryHash;
    if (value == null) {
      synchronized (this) {
        value = entryHash;
        if (value == null) {
          value = CanonicalParticipantHash.dayEntry(this);
          entryHash = value;
        }
      }
    }
    return value;
  }

  private void validateRelations() {
    if (eventInput.isPresent()) {
      ParticipantEventInputV1 event = eventInput.get();
      if (!event.instrumentId().equals(observation.instrumentId())
          || event.dayId() != observation.dayId()
          || event.tick() != observation.tick()) {
        throw new IllegalArgumentException("event must match the observation tick");
      }
    }
  }
}
