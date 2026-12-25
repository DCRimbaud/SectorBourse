/*
 * 职责：承载 Rust ABI153 已校验的公司历史新闻条目及预计算 entryId。
 * 边界：Java 只保存不可变字段并映射生成 DTO；字段闭合、枚举与 entryId 均由 Rust 单源计算。
 */
package org.sectorbourse.contracts.journal;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import sxb.protocol.SxbCompanyNewsArchiveEntryRequestV1T;
import sxb.protocol.SxbCompanyNewsArchiveEntryResponseV1T;
import sxb.protocol.SxbHostSnapshotHostCompanyNewsEntryViewV1T;
import sxb.protocol.SxbOp153ProjectCompanyNewsArchiveRequestV1T;
import sxb.protocol.SxbOp153ProjectCompanyNewsArchiveResultV1T;

/** 公司历史新闻档案中的单条不可变事实。 */
public final class CompanyNewsArchiveEntryV1 {
  /** 历史条目来源类型。 */
  public enum KindV1 {
    PUBLIC_SIGNAL,
    LIFECYCLE_EVENT
  }

  private final String entryId;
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
      String entryId,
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
    this.entryId = Objects.requireNonNull(entryId, "entryId");
    this.companyId = Objects.requireNonNull(companyId, "companyId");
    this.marketId = Objects.requireNonNull(marketId, "marketId");
    this.gameDay = gameDay;
    this.tick = tick;
    this.kind = Objects.requireNonNull(kind, "kind");
    this.sourceId = Objects.requireNonNull(sourceId, "sourceId");
    this.sourceHash = Objects.requireNonNull(sourceHash, "sourceHash");
    this.signalKind = Objects.requireNonNull(signalKind, "signalKind");
    this.effectivePressureDeltaBps =
        Objects.requireNonNull(effectivePressureDeltaBps, "effectivePressureDeltaBps");
    this.lifecycleReason = Objects.requireNonNull(lifecycleReason, "lifecycleReason");
  }

  /** 通过 ABI153 校验原始字段并映射 Rust 返回的规范条目。 */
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
    SxbOp153ProjectCompanyNewsArchiveRequestV1T request =
        CompanyNewsArchiveProtocolV1.request(CompanyNewsArchiveProtocolV1.PROJECT_ENTRY);
    request.setEntries(
        new SxbCompanyNewsArchiveEntryRequestV1T[] {
          CompanyNewsArchiveProtocolV1.candidate(
              companyId,
              marketId,
              gameDay,
              tick,
              kind,
              sourceId,
              sourceHash,
              signalKind,
              effectivePressureDeltaBps,
              lifecycleReason)
        });
    SxbOp153ProjectCompanyNewsArchiveResultV1T result =
        CompanyNewsArchiveProtocolV1.invoke(request);
    SxbCompanyNewsArchiveEntryResponseV1T[] entries = result.getEntries();
    if (entries == null || entries.length != 1) {
      throw new IllegalStateException("company news archive entry projection is incomplete");
    }
    return fromWire(entries[0]);
  }

  /** 将 ABI122 host snapshot 的 Rust 规范化条目映射为不可变 DTO。 */
  public static CompanyNewsArchiveEntryV1 fromHostSnapshotEntry(
      SxbHostSnapshotHostCompanyNewsEntryViewV1T value) {
    Objects.requireNonNull(value, "value");
    return new CompanyNewsArchiveEntryV1(
        Objects.requireNonNull(value.getEntryId(), "entryId"),
        Objects.requireNonNull(value.getCompanyId(), "companyId"),
        optionalText(value.getMarketId()),
        value.getGameDay(),
        value.getTick(),
        parseKind(value.getKind()),
        Objects.requireNonNull(value.getSourceId(), "sourceId"),
        Objects.requireNonNull(value.getSourceHash(), "sourceHash"),
        optionalSignalKind(value.getSignalKind()),
        value.getHasEffectivePressureDeltaBps()
            ? OptionalLong.of(value.getEffectivePressureDeltaBps())
            : OptionalLong.empty(),
        optionalLifecycleReason(value.getLifecycleReason()));
  }

  static CompanyNewsArchiveEntryV1 fromWire(SxbCompanyNewsArchiveEntryResponseV1T value) {
    Objects.requireNonNull(value, "value");
    return new CompanyNewsArchiveEntryV1(
        Objects.requireNonNull(value.getEntryId(), "entryId"),
        Objects.requireNonNull(value.getCompanyId(), "companyId"),
        optionalText(value.getMarketId()),
        value.getGameDay(),
        value.getTick(),
        parseKind(value.getKind()),
        Objects.requireNonNull(value.getSourceId(), "sourceId"),
        Objects.requireNonNull(value.getSourceHash(), "sourceHash"),
        optionalSignalKind(value.getSignalKind()),
        value.getHasEffectivePressureDeltaBps()
            ? OptionalLong.of(value.getEffectivePressureDeltaBps())
            : OptionalLong.empty(),
        optionalLifecycleReason(value.getLifecycleReason()));
  }

  SxbCompanyNewsArchiveEntryRequestV1T encodeCandidate() {
    return CompanyNewsArchiveProtocolV1.candidate(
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
    return entryId;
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
    return entryId.equals(that.entryId)
        && companyId.equals(that.companyId)
        && marketId.equals(that.marketId)
        && gameDay == that.gameDay
        && tick == that.tick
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
        entryId,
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

  private static Optional<String> optionalText(String value) {
    return value == null || value.isEmpty() ? Optional.empty() : Optional.of(value);
  }

  private static KindV1 parseKind(String value) {
    try {
      return KindV1.valueOf(Objects.requireNonNull(value, "kind"));
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "company news archive entry kind is invalid: " + value, failure);
    }
  }

  private static Optional<PublicMarketSignalKindV1> optionalSignalKind(String value) {
    if (value == null || value.isEmpty()) {
      return Optional.empty();
    }
    try {
      return Optional.of(PublicMarketSignalKindV1.valueOf(value));
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "company news archive signal kind is invalid: " + value, failure);
    }
  }

  private static Optional<CompanyLifecycleReasonCodeV1> optionalLifecycleReason(String value) {
    if (value == null || value.isEmpty()) {
      return Optional.empty();
    }
    try {
      return Optional.of(CompanyLifecycleReasonCodeV1.valueOf(value));
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "company news archive lifecycle reason is invalid: " + value, failure);
    }
  }
}
