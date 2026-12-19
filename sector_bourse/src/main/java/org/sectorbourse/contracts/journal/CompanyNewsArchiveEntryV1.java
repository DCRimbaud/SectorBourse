/*
 * 职责：保存一条不依赖本地化或 UI 的公司历史新闻结构化事实。
 * 边界：只存公开来源身份、日期/价格口径必要字段、加权压力或生命周期原因，不存显示文案。
 * 失败语义：标识、哈希、日期、枚举/压力组合不一致时拒绝构造。
 */
package org.sectorbourse.contracts.journal;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.regex.Pattern;
import org.sectorbourse.contracts.company.CompanyLifecycleEventV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 公司历史新闻档案中的单条不可变事实。 */
public final class CompanyNewsArchiveEntryV1 {
  private static final Pattern STABLE_ID = Pattern.compile("^[A-Za-z0-9._:-]{1,160}$");
  private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");

  /** 历史条目来源类型。 */
  public enum KindV1 {
    PUBLIC_SIGNAL,
    LIFECYCLE_EVENT
  }

  private final String companyId;
  private final Optional<String> marketId;
  private final long gameDay;
  private final long tick;
  private final KindV1 kind;
  private final String sourceId;
  private final String sourceHash;
  private final Optional<PublicMarketSignalKindV1> signalKind;
  private final OptionalLong effectivePressureDeltaBps;
  private final Optional<CompanyLifecycleReasonCodeV1> lifecycleReason;

  private CompanyNewsArchiveEntryV1(
      String companyId,
      Optional<String> marketId,
      long gameDay,
      long tick,
      KindV1 kind,
      String sourceId,
      String sourceHash,
      Optional<PublicMarketSignalKindV1> signalKind,
      OptionalLong effectivePressureDeltaBps,
      Optional<CompanyLifecycleReasonCodeV1> lifecycleReason) {
    this.companyId = requireStableId(companyId, "companyId");
    this.marketId = requireOptionalStableId(marketId, "marketId");
    if (gameDay < 0L || tick < 0L) {
      throw new IllegalArgumentException("archive gameDay and tick must be non-negative");
    }
    this.gameDay = gameDay;
    this.tick = tick;
    this.kind = Objects.requireNonNull(kind, "kind");
    this.sourceId = requireStableId(sourceId, "sourceId");
    this.sourceHash = requireSha256(sourceHash, "sourceHash");
    this.signalKind = Objects.requireNonNull(signalKind, "signalKind");
    this.effectivePressureDeltaBps =
        Objects.requireNonNull(effectivePressureDeltaBps, "effectivePressureDeltaBps");
    this.lifecycleReason = Objects.requireNonNull(lifecycleReason, "lifecycleReason");
    if (kind == KindV1.PUBLIC_SIGNAL) {
      if (!marketId.isPresent()
          || !signalKind.isPresent()
          || !effectivePressureDeltaBps.isPresent()
          || lifecycleReason.isPresent()) {
        throw new IllegalArgumentException("public signal archive entry fields do not close");
      }
    } else if (marketId.isPresent()
        || signalKind.isPresent()
        || effectivePressureDeltaBps.isPresent()
        || !lifecycleReason.isPresent()) {
      throw new IllegalArgumentException("lifecycle archive entry fields do not close");
    }
  }

  /** 从公开市场信号冻结一条公司历史新闻。 */
  public static CompanyNewsArchiveEntryV1 fromSignal(
      String companyId, PublicMarketSignalV1 signal, long observedDay, long observedTick) {
    Objects.requireNonNull(signal, "signal");
    if (observedDay < signal.sourceDay() || observedTick < 0L) {
      throw new IllegalArgumentException("signal observation precedes its source day");
    }
    long eventTick = observedDay == signal.sourceDay() ? observedTick : 0L;
    return new CompanyNewsArchiveEntryV1(
        companyId,
        Optional.of(signal.marketId()),
        signal.sourceDay(),
        eventTick,
        KindV1.PUBLIC_SIGNAL,
        signal.sourceId(),
        signal.sourceHash(),
        Optional.of(signal.kind()),
        OptionalLong.of(signal.effectivePressureDeltaBps().minorUnits()),
        Optional.<CompanyLifecycleReasonCodeV1>empty());
  }

  /** 从已提交公司生命周期事件冻结一条历史新闻。 */
  public static CompanyNewsArchiveEntryV1 fromLifecycleEvent(CompanyLifecycleEventV1 event) {
    Objects.requireNonNull(event, "event");
    return new CompanyNewsArchiveEntryV1(
        event.companyId(),
        Optional.<String>empty(),
        event.gameDay(),
        0L,
        KindV1.LIFECYCLE_EVENT,
        event.eventId(),
        event.eventHash(),
        Optional.<PublicMarketSignalKindV1>empty(),
        OptionalLong.empty(),
        Optional.of(event.reasonCode()));
  }

  /** 从规范 codec 字段恢复一条已校验档案事实。 */
  public static CompanyNewsArchiveEntryV1 restore(
      String companyId,
      Optional<String> marketId,
      long gameDay,
      long tick,
      KindV1 kind,
      String sourceId,
      String sourceHash,
      Optional<PublicMarketSignalKindV1> signalKind,
      OptionalLong effectivePressureDeltaBps,
      Optional<CompanyLifecycleReasonCodeV1> lifecycleReason) {
    return new CompanyNewsArchiveEntryV1(
        companyId,
        marketId,
        gameDay,
        tick,
        kind,
        sourceId,
        sourceHash,
        signalKind,
        effectivePressureDeltaBps,
        lifecycleReason);
  }

  public String entryId() {
    return companyId + ":" + kind.name() + ":" + sourceHash;
  }

  public String companyId() {
    return companyId;
  }

  public Optional<String> marketId() {
    return marketId;
  }

  public long gameDay() {
    return gameDay;
  }

  public long tick() {
    return tick;
  }

  public KindV1 kind() {
    return kind;
  }

  public String sourceId() {
    return sourceId;
  }

  public String sourceHash() {
    return sourceHash;
  }

  public Optional<PublicMarketSignalKindV1> signalKind() {
    return signalKind;
  }

  public OptionalLong effectivePressureDeltaBps() {
    return effectivePressureDeltaBps;
  }

  public Optional<CompanyLifecycleReasonCodeV1> lifecycleReason() {
    return lifecycleReason;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompanyNewsArchiveEntryV1)) {
      return false;
    }
    CompanyNewsArchiveEntryV1 that = (CompanyNewsArchiveEntryV1) other;
    return gameDay == that.gameDay
        && tick == that.tick
        && companyId.equals(that.companyId)
        && marketId.equals(that.marketId)
        && kind == that.kind
        && sourceId.equals(that.sourceId)
        && sourceHash.equals(that.sourceHash)
        && signalKind.equals(that.signalKind)
        && effectivePressureDeltaBps.equals(that.effectivePressureDeltaBps)
        && lifecycleReason.equals(that.lifecycleReason);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        companyId,
        marketId,
        gameDay,
        tick,
        kind,
        sourceId,
        sourceHash,
        signalKind,
        effectivePressureDeltaBps,
        lifecycleReason);
  }

  private static Optional<String> requireOptionalStableId(Optional<String> value, String field) {
    Optional<String> checked = Objects.requireNonNull(value, field);
    return checked.isPresent() ? Optional.of(requireStableId(checked.get(), field)) : checked;
  }

  private static String requireStableId(String value, String field) {
    Objects.requireNonNull(value, field);
    if (!STABLE_ID.matcher(value).matches()) {
      throw new IllegalArgumentException(field + " must be a stable ASCII identifier");
    }
    return value;
  }

  private static String requireSha256(String value, String field) {
    Objects.requireNonNull(value, field);
    if (!SHA256.matcher(value).matches()) {
      throw new IllegalArgumentException(field + " must be lower-case SHA-256");
    }
    return value;
  }
}
