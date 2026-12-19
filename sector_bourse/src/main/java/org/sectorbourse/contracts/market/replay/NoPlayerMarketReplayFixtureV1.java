// 无玩家市场回放的确定性测试夹具，承载种子、生成标识、品种定义、参与者策略与事件输入。
// 边界约束：天数 1 到 366、最多 100 只股票加一个指数、tickShareFactor 限于单位区间、configHash 不得为创世哈希。
// 366 个日点允许 day 0 到 day 365 形成完整 365 日远期标签；生产 365 天回放基准仍使用 365。
// 事件按品种、日、tick、事件 ID 排序去重，必须引用已定义品种且落在回放窗口内，每品种每 tick 至多一个事件。
// fixtureHash 在构造时由 CanonicalReplayHash 基于定义与事件输入哈希派生，实例完全不可变。

package org.sectorbourse.contracts.market.replay;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.market.InstrumentKind;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;

/** 用于无玩家市场回放的不可变确定性测试夹具。 */
public final class NoPlayerMarketReplayFixtureV1 {
  /** V1 夹具接受的最大回放日点数；包含 day 0..365 以支持 365 日远期标签。 */
  public static final int MAX_DAYS = 366;

  /** V1 夹具接受的最大股票定义数量。 */
  public static final int MAX_STOCKS = 100;

  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String fixtureId;
  private final long seed;
  private final String generationId;
  private final int ticksPerDay;
  private final int days;
  private final String configHash;
  private final List<NoPlayerMarketInstrumentDefinitionV1> instruments;
  private final ParticipantFlowPolicyV1 participantPolicy;
  private final RatePpm tickShareFactor;
  private final List<ParticipantEventInputV1> events;
  private final String fixtureHash;

  private NoPlayerMarketReplayFixtureV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String fixtureId,
      long seed,
      String generationId,
      int ticksPerDay,
      int days,
      String configHash,
      List<NoPlayerMarketInstrumentDefinitionV1> instruments,
      ParticipantFlowPolicyV1 participantPolicy,
      RatePpm tickShareFactor,
      List<ParticipantEventInputV1> events) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    if (ticksPerDay <= 0) {
      throw new IllegalArgumentException("ticksPerDay must be positive");
    }
    if (days <= 0 || days > MAX_DAYS) {
      throw new IllegalArgumentException("days must be in [1, 366]");
    }
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.fixtureId = ReplayContractText.requireStableId(fixtureId, "fixtureId");
    this.seed = seed;
    this.generationId = ReplayContractText.requireGenerationId(generationId, "generationId");
    this.ticksPerDay = ticksPerDay;
    this.days = days;
    this.configHash = requireNonGenesisHash(configHash, "configHash");
    this.instruments = immutableInstruments(instruments);
    this.participantPolicy = Objects.requireNonNull(participantPolicy, "participantPolicy");
    this.tickShareFactor = requireUnitInterval(tickShareFactor, "tickShareFactor");
    this.events = immutableEvents(events);
    validateEvents();
    this.fixtureHash = CanonicalReplayHash.fixture(this);
  }

  /**
   * 创建一个经过校验的无玩家回放夹具。
   *
   * @param schemaVersion 模式版本，固定为 1
   * @param canonicalEncodingVersion 规范编码版本，固定为 1
   * @param fixtureId 稳定的夹具标识
   * @param seed 完整的有符号确定性种子
   * @param generationId 十位数的生成标识
   * @param ticksPerDay 正的 tick 数量
   * @param days 从 1 到 366 的回放日点数
   * @param configHash 非创世配置哈希
   * @param instruments 1 到 101 个唯一的股票或指数定义
   * @param participantPolicy 带版本的参与者策略
   * @param tickShareFactor 单位区间内的分配形状因子
   * @param events 确定性的参与者事件输入
   * @return 带有派生哈希的不可变夹具
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果某个字段或覆盖关系无效
   */
  public static NoPlayerMarketReplayFixtureV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String fixtureId,
      long seed,
      String generationId,
      int ticksPerDay,
      int days,
      String configHash,
      List<NoPlayerMarketInstrumentDefinitionV1> instruments,
      ParticipantFlowPolicyV1 participantPolicy,
      RatePpm tickShareFactor,
      List<ParticipantEventInputV1> events) {
    return new NoPlayerMarketReplayFixtureV1(
        schemaVersion,
        canonicalEncodingVersion,
        fixtureId,
        seed,
        generationId,
        ticksPerDay,
        days,
        configHash,
        instruments,
        participantPolicy,
        tickShareFactor,
        events);
  }

  /**
   * 返回模式版本。
   *
   * @return 固定的模式版本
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
   * 返回夹具标识。
   *
   * @return 稳定的夹具 ID
   */
  public String fixtureId() {
    return fixtureId;
  }

  /**
   * 返回种子。
   *
   * @return 确定性种子
   */
  public long seed() {
    return seed;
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
   * 返回每天的 tick 数量。
   *
   * @return 正的 tick 数量
   */
  public int ticksPerDay() {
    return ticksPerDay;
  }

  /**
   * 返回回放天数。
   *
   * @return 从 1 到 366 的数量
   */
  public int days() {
    return days;
  }

  /**
   * 返回配置哈希。
   *
   * @return 非创世配置哈希
   */
  public String configHash() {
    return configHash;
  }

  /**
   * 返回不可变的证券定义。
   *
   * @return 不可修改的定义列表
   */
  public List<NoPlayerMarketInstrumentDefinitionV1> instruments() {
    return Collections.unmodifiableList(
        new ArrayList<NoPlayerMarketInstrumentDefinitionV1>(instruments));
  }

  /**
   * 返回参与者策略。
   *
   * @return 带版本的策略
   */
  public ParticipantFlowPolicyV1 participantPolicy() {
    return participantPolicy;
  }

  /**
   * 返回 tick 份额因子。
   *
   * @return 单位区间内的因子
   */
  public RatePpm tickShareFactor() {
    return tickShareFactor;
  }

  /**
   * 返回不可变的已排序事件输入。
   *
   * @return 不可修改的事件列表
   */
  public List<ParticipantEventInputV1> events() {
    return Collections.unmodifiableList(new ArrayList<ParticipantEventInputV1>(events));
  }

  /**
   * 返回派生的夹具哈希。
   *
   * @return 小写的 SHA-256 值
   */
  public String fixtureHash() {
    return fixtureHash;
  }

  List<String> definitionHashes() {
    List<String> hashes = new ArrayList<String>(instruments.size());
    for (NoPlayerMarketInstrumentDefinitionV1 instrument : instruments) {
      hashes.add(instrument.definitionHash());
    }
    return hashes;
  }

  List<String> eventInputHashes() {
    List<String> hashes = new ArrayList<String>(events.size());
    for (ParticipantEventInputV1 event : events) {
      hashes.add(event.inputHash());
    }
    return hashes;
  }

  private static List<NoPlayerMarketInstrumentDefinitionV1> immutableInstruments(
      List<NoPlayerMarketInstrumentDefinitionV1> values) {
    Objects.requireNonNull(values, "instruments");
    if (values.isEmpty() || values.size() > MAX_STOCKS + 1) {
      throw new IllegalArgumentException("instruments must contain between one and 101 entries");
    }
    List<NoPlayerMarketInstrumentDefinitionV1> copied =
        new ArrayList<NoPlayerMarketInstrumentDefinitionV1>(values.size());
    Set<String> identities = new HashSet<String>();
    int stocks = 0;
    int indices = 0;
    for (NoPlayerMarketInstrumentDefinitionV1 value : values) {
      NoPlayerMarketInstrumentDefinitionV1 checked =
          Objects.requireNonNull(value, "instrument element");
      if (!identities.add(checked.instrumentId())) {
        throw new IllegalArgumentException("instrument identities must be unique");
      }
      if (checked.instrumentKind() == InstrumentKind.STOCK) {
        stocks++;
      } else if (checked.instrumentKind() == InstrumentKind.INDEX) {
        indices++;
      }
      copied.add(checked);
    }
    if (stocks > MAX_STOCKS || indices > 1) {
      throw new IllegalArgumentException("replay supports at most 100 stocks and one index");
    }
    return Collections.unmodifiableList(copied);
  }

  private static List<ParticipantEventInputV1> immutableEvents(
      List<ParticipantEventInputV1> values) {
    Objects.requireNonNull(values, "events");
    List<ParticipantEventInputV1> copied = new ArrayList<ParticipantEventInputV1>(values.size());
    for (ParticipantEventInputV1 value : values) {
      copied.add(Objects.requireNonNull(value, "event element"));
    }
    Collections.sort(
        copied,
        new Comparator<ParticipantEventInputV1>() {
          @Override
          public int compare(ParticipantEventInputV1 left, ParticipantEventInputV1 right) {
            int instrument = left.instrumentId().compareTo(right.instrumentId());
            if (instrument != 0) {
              return instrument;
            }
            int day = Long.compare(left.dayId(), right.dayId());
            if (day != 0) {
              return day;
            }
            int tick = Long.compare(left.tick(), right.tick());
            return tick != 0 ? tick : left.eventId().compareTo(right.eventId());
          }
        });
    return Collections.unmodifiableList(copied);
  }

  private void validateEvents() {
    Set<String> eventKeys = new HashSet<String>();
    Set<String> instrumentsById = new HashSet<String>();
    for (NoPlayerMarketInstrumentDefinitionV1 instrument : instruments) {
      instrumentsById.add(instrument.instrumentId());
    }
    for (ParticipantEventInputV1 event : events) {
      if (!instrumentsById.contains(event.instrumentId())) {
        throw new IllegalArgumentException("event references an unknown instrument");
      }
      if (event.dayId() >= days || event.tick() >= ticksPerDay) {
        throw new IllegalArgumentException("event lies outside the replay fixture window");
      }
      String key = event.instrumentId() + "|" + event.dayId() + "|" + event.tick();
      if (!eventKeys.add(key)) {
        throw new IllegalArgumentException("at most one event is allowed per instrument tick");
      }
    }
  }

  private static RatePpm requireUnitInterval(RatePpm value, String label) {
    Objects.requireNonNull(value, label);
    if (value.ppm() < 0L || value.ppm() > RatePpm.UNIT_INTERVAL_MAX_PPM) {
      throw new IllegalArgumentException(label + " must be in [0, 1000000]");
    }
    return value;
  }

  private static String requireNonGenesisHash(String value, String label) {
    String checked = ReplayContractText.requireHashRef(value, label);
    if (org.sectorbourse.contracts.market.MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH.equals(
        checked)) {
      throw new IllegalArgumentException(label + " must not be genesis");
    }
    return checked;
  }
}
