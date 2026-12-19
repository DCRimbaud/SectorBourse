/*
 * 职责：绑定单账户已提交 ledger、lot 和当前市场状态，并计算快照身份摘要。
 * 边界：字段范围、哈希与跨对象身份必须一致；该身份只用于诊断/一致性，不是持久 save token。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.Objects;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 单个核心会话 runtime 中一个账户的不可变已提交快照身份。
 *
 * <p>该身份绑定精确 ledger 版本与哈希、lot 版本与载荷哈希，以及当前已提交市场状态。它适用于 诊断与一致性断言，但不是持久 save token。
 */
public final class SessionRuntimeSnapshotIdentityV1 {
  /** runtime 的可见 ASCII 标识。 最大长度 128。 不变量：必须与生成该快照的 runtime 身份完全一致。 */
  private final String runtimeId;

  /** 快照所属保存代际。 全部账户、lot 和市场证据必须同代。 不得混用不同代 owner。 */
  private final GenerationId generationId;

  /** 账户标识。 最大长度 64。 不变量：ledger 与 lot 证据必须属于该账户。 */
  private final String accountId;

  /** 已提交账户 ledger 版本。 范围：大于等于 0。 必须与 ledger hash 对应同一提交点。 */
  private final long ledgerVersion;

  /** 已提交账户 ledger 的 canonical 哈希。 格式：64 位小写 SHA-256。 不变量：不能与 ledgerVersion 分离更新。 */
  private final String ledgerHash;

  /** 已提交持仓 lot 版本。 范围：大于等于 0。 必须与 position hash 对应同一提交点。 */
  private final long positionVersion;

  /** 已提交持仓 lot 载荷的 canonical 哈希。 格式：64 位小写 SHA-256。 不变量：包含全部 lot 字段和账户归属。 */
  private final String positionHash;

  /** 当前已提交市场的工具标识。 最大长度 128。 不变量：必须与市场 snapshot/day/impact 三份证据一致。 */
  private final String instrumentId;

  /** 当前已提交市场 tick。 范围：大于等于 0。 不得用未提交候选 tick 生成快照身份。 */
  private final long marketTick;

  /** 当前已提交市场日。 范围：大于等于 0。 必须与 day-state 和快照提交点一致。 */
  private final long marketDayId;

  /** 当前已提交市场状态版本。 范围：大于等于 0。 不变量：与三份市场对象哈希共同描述一个闭包。 */
  private final long marketStateVersion;

  /** 已提交 liquidity snapshot 哈希。 格式：64 位小写 SHA-256。 不得使用 UI 报价或候选状态替代。 */
  private final String marketSnapshotHash;

  /** 已提交 liquidity day-state 哈希。 格式：64 位小写 SHA-256。 必须与 market day 和消费预算闭合。 */
  private final String marketDayStateHash;

  /** 已提交 impact-state 哈希。 格式：64 位小写 SHA-256。 不得在未重新计算闭包时替换。 */
  private final String marketImpactStateHash;

  /** 当前已提交可执行价格。 单位：Price raw。 范围：严格为正。 */
  private final long executablePriceRaw;

  /** 当前已提交工具生命周期状态。 不变量：必须来自同一市场提交点。 不得由调用方覆盖为 tradable。 */
  private final InstrumentStatus instrumentStatus;

  /** 当前已提交执行可用性。 不变量：必须与 instrumentStatus 和可执行价格一致。 不可用时不得伪造可执行报价。 */
  private final InstrumentAvailability availability;

  /** 全部快照身份字段的 canonical 摘要。 */
  private final String identityHash;

  /** 使用 runtime 屏障内读取的证据创建身份。 */
  SessionRuntimeSnapshotIdentityV1(
      String runtimeId,
      GenerationId generationId,
      String accountId,
      long ledgerVersion,
      String ledgerHash,
      long positionVersion,
      String positionHash,
      String instrumentId,
      long marketTick,
      long marketDayId,
      long marketStateVersion,
      String marketSnapshotHash,
      String marketDayStateHash,
      String marketImpactStateHash,
      long executablePriceRaw,
      InstrumentStatus instrumentStatus,
      InstrumentAvailability availability) {
    this.runtimeId = SessionRuntimeText.requireIdentifier(runtimeId, "runtimeId", 128);
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.accountId = SessionRuntimeText.requireIdentifier(accountId, "accountId", 64);
    if (ledgerVersion < 0L || positionVersion < 0L || marketTick < 0L || marketDayId < 0L) {
      throw new IllegalArgumentException("snapshot counters must be non-negative");
    }
    if (marketStateVersion < 0L || executablePriceRaw <= 0L) {
      throw new IllegalArgumentException("market state version or executable price is invalid");
    }
    this.ledgerVersion = ledgerVersion;
    this.ledgerHash = SessionRuntimeText.requireSha256(ledgerHash, "ledgerHash");
    this.positionVersion = positionVersion;
    this.positionHash = SessionRuntimeText.requireSha256(positionHash, "positionHash");
    this.instrumentId = SessionRuntimeText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.marketTick = marketTick;
    this.marketDayId = marketDayId;
    this.marketStateVersion = marketStateVersion;
    this.marketSnapshotHash =
        SessionRuntimeText.requireSha256(marketSnapshotHash, "marketSnapshotHash");
    this.marketDayStateHash =
        SessionRuntimeText.requireSha256(marketDayStateHash, "marketDayStateHash");
    this.marketImpactStateHash =
        SessionRuntimeText.requireSha256(marketImpactStateHash, "marketImpactStateHash");
    this.executablePriceRaw = executablePriceRaw;
    this.instrumentStatus = Objects.requireNonNull(instrumentStatus, "instrumentStatus");
    this.availability = Objects.requireNonNull(availability, "availability");
    this.identityHash =
        SessionRuntimeDigest.sha256(
            "SECTOR_BOURSE_SESSION_RUNTIME_SNAPSHOT_V1",
            runtimeId,
            generationId.value(),
            accountId,
            Long.toString(ledgerVersion),
            ledgerHash,
            Long.toString(positionVersion),
            positionHash,
            instrumentId,
            Long.toString(marketTick),
            Long.toString(marketDayId),
            Long.toString(marketStateVersion),
            marketSnapshotHash,
            marketDayStateHash,
            marketImpactStateHash,
            Long.toString(executablePriceRaw),
            instrumentStatus.name(),
            availability.name());
  }

  /** 返回快照绑定的 runtime 标识。 格式：最多 128 字符的可见 ASCII。 用途：核对快照与活动 runtime 身份。 */
  public String runtimeId() {
    return runtimeId;
  }

  /** 返回快照所属保存代际。 用途：拒绝跨代恢复和混用 owner。 不变量：全部证据必须与此代际一致。 */
  public GenerationId generationId() {
    return generationId;
  }

  /** 返回快照绑定的账户标识。 格式：最多 64 字符的可见 ASCII。 不变量：ledger 和 lot 证据必须属于该账户。 */
  public String accountId() {
    return accountId;
  }

  /** 返回已提交 ledger 版本。 范围：大于等于 0。 必须与 {@link #ledgerHash()} 对应同一提交点。 */
  public long ledgerVersion() {
    return ledgerVersion;
  }

  /** 返回已提交 ledger 的 canonical 哈希。 格式：64 位小写 SHA-256。 失败边界：格式不符时构造阶段即拒绝。 */
  public String ledgerHash() {
    return ledgerHash;
  }

  /** 返回已提交持仓 lot 版本。 范围：大于等于 0。 必须与 {@link #positionHash()} 对应同一提交点。 */
  public long positionVersion() {
    return positionVersion;
  }

  /** 返回持仓 lot 载荷的 canonical 哈希。 格式：64 位小写 SHA-256。 不变量：包含全部 lot 数据和账户归属。 */
  public String positionHash() {
    return positionHash;
  }

  /** 返回当前已提交市场的工具标识。 格式：可见 ASCII，最大长度 128。 用途：绑定市场三份对象证据与持仓工具。 */
  public String instrumentId() {
    return instrumentId;
  }

  /** 返回当前已提交市场 tick。 范围：大于等于 0。 不变量：不得来自未提交候选状态。 */
  public long marketTick() {
    return marketTick;
  }

  /** 返回当前已提交市场日。 范围：大于等于 0。 必须与 liquidity day-state 和闭市状态一致。 */
  public long marketDayId() {
    return marketDayId;
  }

  /** 返回当前已提交市场状态版本。 范围：大于等于 0。 不变量：与三份市场对象哈希共同形成闭包。 */
  public long marketStateVersion() {
    return marketStateVersion;
  }

  /** 返回 liquidity snapshot 的已提交哈希。 格式：64 位小写 SHA-256。 不得以 UI 报价或候选快照替代。 */
  public String marketSnapshotHash() {
    return marketSnapshotHash;
  }

  /** 返回 liquidity day-state 的已提交哈希。 格式：64 位小写 SHA-256。 必须与市场日和预算消费闭合。 */
  public String marketDayStateHash() {
    return marketDayStateHash;
  }

  /** 返回 impact-state 的已提交哈希。 格式：64 位小写 SHA-256。 不变量：与市场 snapshot 和转换策略一致。 */
  public String marketImpactStateHash() {
    return marketImpactStateHash;
  }

  /** 返回当前已提交可执行价格。 单位：Price raw。 范围：严格为正，否则构造失败。 */
  public long executablePriceRaw() {
    return executablePriceRaw;
  }

  /** 返回当前已提交工具生命周期状态。 不变量：不得与可执行价格和市场提交点冲突。 用途：诊断暂停、存活或终止市场。 */
  public InstrumentStatus instrumentStatus() {
    return instrumentStatus;
  }

  /** 返回当前已提交执行可用性。 不变量：不可用市场不得提供可执行价格。 用途：拒绝由陈旧或停牌状态构造成交。 */
  public InstrumentAvailability availability() {
    return availability;
  }

  /** 返回全部快照身份字段的 canonical 摘要。 格式：64 位小写 SHA-256。 不变量：任一字段变化都必须改变摘要。 */
  public String identityHash() {
    return identityHash;
  }

  /** 比较全部快照身份字段。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof SessionRuntimeSnapshotIdentityV1)) {
      return false;
    }
    SessionRuntimeSnapshotIdentityV1 that = (SessionRuntimeSnapshotIdentityV1) other;
    return ledgerVersion == that.ledgerVersion
        && positionVersion == that.positionVersion
        && marketTick == that.marketTick
        && marketDayId == that.marketDayId
        && marketStateVersion == that.marketStateVersion
        && executablePriceRaw == that.executablePriceRaw
        && runtimeId.equals(that.runtimeId)
        && generationId.equals(that.generationId)
        && accountId.equals(that.accountId)
        && ledgerHash.equals(that.ledgerHash)
        && positionHash.equals(that.positionHash)
        && instrumentId.equals(that.instrumentId)
        && marketSnapshotHash.equals(that.marketSnapshotHash)
        && marketDayStateHash.equals(that.marketDayStateHash)
        && marketImpactStateHash.equals(that.marketImpactStateHash)
        && instrumentStatus == that.instrumentStatus
        && availability == that.availability
        && identityHash.equals(that.identityHash);
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希值。 */
  @Override
  public int hashCode() {
    return Objects.hash(
        runtimeId,
        generationId,
        accountId,
        ledgerVersion,
        ledgerHash,
        positionVersion,
        positionHash,
        instrumentId,
        marketTick,
        marketDayId,
        marketStateVersion,
        marketSnapshotHash,
        marketDayStateHash,
        marketImpactStateHash,
        executablePriceRaw,
        instrumentStatus,
        availability,
        identityHash);
  }
}
