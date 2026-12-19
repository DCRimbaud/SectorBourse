// 单个行情 tick 的不可变参与者类别覆盖记录，构造时校验并派生 coverageHash。
// 不变量：schema 与编码版本固定为 1，dayId、tick、eventInputCount 非负，类别列表唯一且按枚举序。
// coverageHash 在构造时一次性计算，之后不可变；coveredClasses 对外返回防御性副本。
// 失败语义：null 或非法字段在 create 中抛出异常，不产生部分初始化对象。

package org.sectorbourse.contracts.participant;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.MarketSchemaVersions;

/** 单个行情 tick 的不可变参与者类别覆盖。 */
public final class ParticipantCoverageV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String coverageId;
  private final String instrumentId;
  private final long dayId;
  private final long tick;
  private final String generationId;
  private final List<ParticipantClassV1> coveredClasses;
  private final int eventInputCount;
  private final DataQuality dataQuality;
  private final String coverageHash;

  private ParticipantCoverageV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String coverageId,
      String instrumentId,
      long dayId,
      long tick,
      String generationId,
      List<ParticipantClassV1> coveredClasses,
      int eventInputCount,
      DataQuality dataQuality) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    ParticipantContractText.requireNonNegative(dayId, "dayId");
    ParticipantContractText.requireNonNegative(tick, "tick");
    ParticipantContractText.requireNonNegative(eventInputCount, "eventInputCount");
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.coverageId = ParticipantContractText.requireStableId(coverageId, "coverageId");
    this.instrumentId = ParticipantContractText.requireInstrumentId(instrumentId, "instrumentId");
    this.dayId = dayId;
    this.tick = tick;
    this.generationId = ParticipantContractText.requireGenerationId(generationId, "generationId");
    this.coveredClasses =
        ParticipantContractText.immutableClasses(coveredClasses, "coveredClasses");
    this.eventInputCount = eventInputCount;
    this.dataQuality = Objects.requireNonNull(dataQuality, "dataQuality");
    this.coverageHash = CanonicalParticipantHash.coverage(this);
  }

  /**
   * 创建一条经过校验的参与者覆盖记录。
   *
   * @param schemaVersion schema 版本，固定为 1
   * @param canonicalEncodingVersion 规范编码版本，固定为 1
   * @param coverageId 稳定的覆盖标识
   * @param instrumentId 规范的行情品种标识
   * @param dayId 非负的比赛日
   * @param tick 非负的 tick
   * @param generationId 十位数的生成标识
   * @param coveredClasses 按枚举顺序排列的唯一非空类别列表
   * @param eventInputCount 非负的已应用事件数
   * @param dataQuality 输入数据质量
   * @return 带有派生哈希的不可变覆盖
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果某个字段无效
   */
  public static ParticipantCoverageV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String coverageId,
      String instrumentId,
      long dayId,
      long tick,
      String generationId,
      List<ParticipantClassV1> coveredClasses,
      int eventInputCount,
      DataQuality dataQuality) {
    return new ParticipantCoverageV1(
        schemaVersion,
        canonicalEncodingVersion,
        coverageId,
        instrumentId,
        dayId,
        tick,
        generationId,
        coveredClasses,
        eventInputCount,
        dataQuality);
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
   * 返回稳定的覆盖标识。
   *
   * @return 稳定的覆盖 ID
   */
  public String coverageId() {
    return coverageId;
  }

  /**
   * 返回行情品种标识。
   *
   * @return 行情品种 ID
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回比赛日。
   *
   * @return 非负的比赛日
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回 tick。
   *
   * @return 非负的 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回生成标识。
   *
   * @return 十位数的生成 ID
   */
  public String generationId() {
    return generationId;
  }

  /**
   * 返回不可变的已覆盖类别。
   *
   * @return 不可修改的类别列表
   */
  public List<ParticipantClassV1> coveredClasses() {
    return Collections.unmodifiableList(new ArrayList<ParticipantClassV1>(coveredClasses));
  }

  /**
   * 返回已应用事件数。
   *
   * @return 非负的计数
   */
  public int eventInputCount() {
    return eventInputCount;
  }

  /**
   * 返回数据质量。
   *
   * @return 输入质量
   */
  public DataQuality dataQuality() {
    return dataQuality;
  }

  /**
   * 返回派生的覆盖哈希。
   *
   * @return 小写的 SHA-256 值
   */
  public String coverageHash() {
    return coverageHash;
  }

  List<ParticipantClassV1> rawCoveredClasses() {
    return coveredClasses;
  }
}
