/*
 * 职责：把离散 Campaign 公开事件观察编码给 Rust ABI132，并把 ABI133 返回的持久事实重建为只读观察。
 * 边界：不保存本地事件集合、容量、去重表或过期窗口；幂等、按日裁剪、状态哈希与保存恢复全部由 Rust 负责。
 * 失败语义：写入异常交给 listener 的统一保护边界；读取异常由生产信号端口降级为空事件集，不阻断开盘。
 * 线程/生命周期：仅由当前 Campaign 主线程调用；关闭后读写入口在访问 authority 前返回空结果。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.function.Supplier;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingAuthorityV1;

/** 无本地状态、由 Rust committed 事实存储支撑的 Campaign listener 事件端口。 */
public final class StarsectorCampaignEventJournalV1 {
  /** 隔离测试与无 handle 组合使用的只读空实现。 */
  private static final PortV1 EMPTY_PORT =
      new PortV1() {
        @Override
        public RecordOutcomeV1 record(String requestJson) {
          return null;
        }

        @Override
        public ReadWindowV1 readPending(long currentDay) {
          return null;
        }
      };

  private final PortV1 port;
  private volatile boolean closed;

  /** 创建尚未绑定权威的只读空端口，供仅需组合公开事件的测试或默认构造使用。 */
  public StarsectorCampaignEventJournalV1() {
    this(EMPTY_PORT);
  }

  /**
   * 创建按当前会话动态解析 Rust authority 的生产端口。
   *
   * @param authoritySupplier 当前主线程的唯一 Rust 交易权威；尚未 bootstrap 时允许返回 null
   */
  public StarsectorCampaignEventJournalV1(Supplier<RustTradingAuthorityV1> authoritySupplier) {
    this(new AuthorityPortV1(Objects.requireNonNull(authoritySupplier, "authoritySupplier")));
  }

  StarsectorCampaignEventJournalV1(PortV1 port) {
    this.port = Objects.requireNonNull(port, "port");
  }

  /**
   * 将一条事件观察交给 Rust 幂等写入。
   *
   * @param gameDay 非负游戏日
   * @param signalEligible 是否允许进入市场信号窗口
   * @param observation 不可变事件观察
   * @return 仅当 Rust 新增事实或前移首次观察日时返回 true
   */
  public boolean record(
      long gameDay, boolean signalEligible, GamePublicEventObservation observation) {
    if (closed) {
      return false;
    }
    if (gameDay < 0L) {
      throw new IllegalArgumentException("gameDay must be non-negative");
    }
    Objects.requireNonNull(observation, "observation");
    if (!signalEligible) {
      return false;
    }
    RecordOutcomeV1 result = port.record(requestJson(gameDay, signalEligible, observation));
    if (result == null) {
      return false;
    }
    if (!result.sourceHash().equals(observation.sourceHash())) {
      throw new IllegalStateException(
          "Rust public event sourceHash differs from the host observation");
    }
    return "ADDED".equals(result.outcome())
        || "UPDATED_FIRST_OBSERVED_DAY".equals(result.outcome());
  }

  /**
   * 读取 Rust 当前日与前一游戏日仍可参与信号计算的公开事件。
   *
   * @param currentDay 当前非负游戏日
   * @return 与 Rust 顺序一致且 sourceHash 逐条复核的不可变观察列表
   */
  public List<GamePublicEventObservation> observationsForSignal(long currentDay) {
    if (closed) {
      return Collections.emptyList();
    }
    if (currentDay < 0L) {
      throw new IllegalArgumentException("currentDay must be non-negative");
    }
    ReadWindowV1 result = port.readPending(currentDay);
    if (result == null) {
      return Collections.emptyList();
    }
    if (result.currentDay() != currentDay) {
      throw new IllegalStateException("Rust public event read day differs from the request");
    }
    return Collections.unmodifiableList(new ArrayList<GamePublicEventObservation>(result.events()));
  }

  /** 关闭当前战役端口；关闭后迟到回调不得再访问 authority 或输出事件。 */
  public void close() {
    closed = true;
  }

  /** 返回当前端口是否已随原战役会话关闭。 */
  public boolean isClosed() {
    return closed;
  }

  private static GamePublicEventObservation toObservation(
      LiveRuntimeClientV1.PublicEventFactV1 fact) {
    List<GamePriceUpdateObservation> priceUpdates =
        new ArrayList<GamePriceUpdateObservation>(fact.priceUpdates().size());
    for (LiveRuntimeClientV1.PublicPriceUpdateFactV1 update : fact.priceUpdates()) {
      GamePriceUpdateObservation.StateV1 state;
      try {
        state = GamePriceUpdateObservation.StateV1.valueOf(update.state());
      } catch (IllegalArgumentException failure) {
        throw new IllegalStateException("Rust public price update state is unsupported", failure);
      }
      priceUpdates.add(
          new GamePriceUpdateObservation(
                  update.marketId(),
                  update.commodityId(),
                  state,
                  update.supplyPriceRaw(),
                  update.demandPriceRaw(),
                  update.demandRaw(),
                  update.availableRaw(),
                  update.timestamp())
              .withProjectedSourceHash(update.sourceHash()));
    }
    GamePublicEventObservation observation =
        new GamePublicEventObservation(
            fact.eventType(),
            fact.eventId(),
            fact.stage(),
            fact.marketId(),
            fact.factionId(),
            fact.relatedCommodityIds(),
            priceUpdates);
    if (!observation.sourceHash().equals(fact.sourceHash())) {
      throw new IllegalStateException(
          "Rust persisted public event sourceHash differs from canonical observation");
    }
    return observation;
  }

  private static String requestJson(
      long gameDay, boolean signalEligible, GamePublicEventObservation observation) {
    List<Object> priceUpdates = new ArrayList<Object>(observation.priceUpdates().size());
    for (GamePriceUpdateObservation update : observation.priceUpdates()) {
      Map<String, Object> encoded = new LinkedHashMap<String, Object>();
      encoded.put("marketId", update.marketId());
      encoded.put("commodityId", update.commodityId());
      encoded.put("state", update.state().name());
      encoded.put("supplyPriceRaw", nullableLong(update.supplyPriceRaw()));
      encoded.put("demandPriceRaw", nullableLong(update.demandPriceRaw()));
      encoded.put("demandRaw", nullableLong(update.demandRaw()));
      encoded.put("availableRaw", nullableLong(update.availableRaw()));
      encoded.put("timestamp", Long.valueOf(update.timestamp()));
      priceUpdates.add(encoded);
    }

    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("schemaVersion", Long.valueOf(1L));
    request.put("gameDay", Long.valueOf(gameDay));
    request.put("signalEligible", Boolean.valueOf(signalEligible));
    request.put("eventType", observation.eventType());
    request.put("eventId", observation.eventId());
    request.put("stage", observation.stage());
    request.put("marketId", observation.marketId());
    request.put("factionId", observation.factionId());
    request.put("relatedCommodityIds", observation.relatedCommodityIds());
    request.put("priceUpdates", priceUpdates);
    return LiveRuntimeJsonWriteV1.write(request);
  }

  private static Long nullableLong(OptionalLong value) {
    return value.isPresent() ? Long.valueOf(value.getAsLong()) : null;
  }

  /** nativebridge DTO 与观察层之间的最小测试替身接口。 */
  interface PortV1 {
    RecordOutcomeV1 record(String requestJson);

    ReadWindowV1 readPending(long currentDay);
  }

  /** Rust 写入结果的观察层最小投影。 */
  static final class RecordOutcomeV1 {
    private final String outcome;
    private final String sourceHash;

    RecordOutcomeV1(String outcome, String sourceHash) {
      this.outcome = Objects.requireNonNull(outcome, "outcome");
      this.sourceHash = Objects.requireNonNull(sourceHash, "sourceHash");
    }

    String outcome() {
      return outcome;
    }

    String sourceHash() {
      return sourceHash;
    }
  }

  /** Rust 按日窗口结果的不可变观察投影。 */
  static final class ReadWindowV1 {
    private final long currentDay;
    private final List<GamePublicEventObservation> events;

    ReadWindowV1(long currentDay, List<GamePublicEventObservation> events) {
      if (currentDay < 0L) {
        throw new IllegalArgumentException("currentDay must be non-negative");
      }
      this.currentDay = currentDay;
      this.events =
          Collections.unmodifiableList(
              new ArrayList<GamePublicEventObservation>(Objects.requireNonNull(events, "events")));
    }

    long currentDay() {
      return currentDay;
    }

    List<GamePublicEventObservation> events() {
      return events;
    }
  }

  /** 每次调用都解析当前活动 authority，避免旧 handle 跨 reload 复用。 */
  private static final class AuthorityPortV1 implements PortV1 {
    private final Supplier<RustTradingAuthorityV1> authoritySupplier;

    private AuthorityPortV1(Supplier<RustTradingAuthorityV1> authoritySupplier) {
      this.authoritySupplier = authoritySupplier;
    }

    @Override
    public RecordOutcomeV1 record(String requestJson) {
      RustTradingAuthorityV1 authority = authoritySupplier.get();
      if (authority == null) {
        return null;
      }
      LiveRuntimeClientV1.PublicEventRecordResultV1 result =
          authority.recordPublicEvent(requestJson);
      return new RecordOutcomeV1(result.outcome(), result.sourceHash());
    }

    @Override
    public ReadWindowV1 readPending(long currentDay) {
      RustTradingAuthorityV1 authority = authoritySupplier.get();
      if (authority == null) {
        return null;
      }
      LiveRuntimeClientV1.PublicEventsReadResultV1 result =
          authority.readPendingPublicEvents(currentDay);
      List<GamePublicEventObservation> observations =
          new ArrayList<GamePublicEventObservation>(result.events().size());
      for (LiveRuntimeClientV1.PublicEventFactV1 fact : result.events()) {
        observations.add(toObservation(fact));
      }
      return new ReadWindowV1(result.currentDay(), observations);
    }
  }
}
