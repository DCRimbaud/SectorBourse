// 对单个 Stage 2B 离线市场对象做类型化的对象本地哈希校验：存储哈希与规范重算哈希逐字段比对。
// 每种对象一个 verify 方法，输入为对应 V1 值对象，输出不可变的 OfflineMarketObjectHashVerificationResultV1（MATCH/MISMATCH）。
// 不遍历引用、不验证父子哈希相等、不修复对象、不规范化哈希前缀；跨对象完整性由后续 DAG 验证器承担。
// 入参为 null 抛 NullPointerException；存储或重算哈希违反契约抛 IllegalArgumentException。
// 私有构造器禁止实例化，全部为静态方法。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.OfflineMarketVerificationStatusV1;

/**
 * 逐一验证单个 Stage 2B 离线市场对象所存储的规范哈希。
 *
 * <p>此验证器仅提供类型化的、对象本地的检查。它不会遍历引用，不会验证 父子哈希相等性，不会修复对象，不会规范化哈希前缀，不使用反射，也不暴露 包私有的规范编码器。跨对象完整性属于后续的 DAG
 * 验证器。
 */
public final class OfflineMarketObjectHashVerifier {
  /** 禁止实例化。 */
  private OfflineMarketObjectHashVerifier() {}

  /**
   * 对照其存储的规范哈希验证离线 fixture 来源信息。
   *
   * @param value 要验证的 fixture 来源信息
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyProvenance(
      OfflineFixtureProvenanceV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_FIXTURE_PROVENANCE,
        value.provenanceHash(),
        OfflineCanonicalHash.fixtureProvenance(value));
  }

  /**
   * 对照其存储的规范哈希验证发行方身份投影。
   *
   * @param value 要验证的发行方身份投影
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyIdentityProjection(
      IssuerInstrumentIdentityProjectionV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.ISSUER_INSTRUMENT_IDENTITY_PROJECTION,
        value.projectionHash(),
        OfflineCanonicalHash.issuerInstrumentIdentityProjection(value));
  }

  /**
   * 对照其存储的规范哈希验证保留的离线 tick 策略。
   *
   * @param value 要验证的 tick 策略
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyTickPolicy(
      OfflineTickPolicyV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_TICK_POLICY,
        value.policyHash(),
        OfflineCanonicalHash.offlineTickPolicy(value));
  }

  /**
   * 对照其存储的规范哈希验证 day-open 输入。
   *
   * @param value 要验证的 day-open 输入
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyDayOpenInput(
      OfflineMarketDayOpenInputV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_OPEN_INPUT,
        value.openInputHash(),
        OfflineCanonicalHash.dayOpenInput(value));
  }

  /**
   * 对照其存储的规范哈希验证 tick 输入。
   *
   * @param value 要验证的 tick 输入
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyTickInput(
      OfflineMarketTickInputV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_MARKET_TICK_INPUT,
        value.tickInputHash(),
        OfflineCanonicalHash.tickInput(value));
  }

  /**
   * 对照其存储的规范哈希验证 day-close 输入。
   *
   * @param value 要验证的 day-close 输入
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyDayCloseInput(
      OfflineMarketDayCloseInputV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_CLOSE_INPUT,
        value.closeInputHash(),
        OfflineCanonicalHash.dayCloseInput(value));
  }

  /**
   * 对照其存储的规范哈希验证 day-open 命令。
   *
   * @param value 要验证的 day-open 命令
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyDayOpenCommand(
      OfflineMarketDayOpenCommandV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_OPEN_COMMAND,
        value.commandHash(),
        OfflineCanonicalHash.dayOpenCommand(value));
  }

  /**
   * 对照其存储的规范哈希验证 tick 命令。
   *
   * @param value 要验证的 tick 命令
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyTickCommand(
      OfflineMarketTickCommandV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_MARKET_TICK_COMMAND,
        value.commandHash(),
        OfflineCanonicalHash.tickCommand(value));
  }

  /**
   * 对照其存储的规范哈希验证 day-close 命令。
   *
   * @param value 要验证的 day-close 命令
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyDayCloseCommand(
      OfflineMarketDayCloseCommandV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_CLOSE_COMMAND,
        value.commandHash(),
        OfflineCanonicalHash.dayCloseCommand(value));
  }

  /**
   * 对照其存储的规范哈希验证开盘上下文。
   *
   * @param value 要验证的开盘上下文
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyOpenContext(
      OfflineMarketOpenContextV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_MARKET_OPEN_CONTEXT,
        value.openContextHash(),
        OfflineCanonicalHash.openContext(value));
  }

  /**
   * 对照其存储的规范哈希验证收盘日摘要。
   *
   * @param value 要验证的日摘要
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyDaySummary(
      OfflineMarketDaySummaryV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_SUMMARY,
        value.summaryHash(),
        OfflineCanonicalHash.daySummary(value));
  }

  /**
   * 对照其存储的规范哈希验证提交头。
   *
   * @param value 要验证的提交头
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyCommitHeader(
      OfflineMarketCommitHeaderV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER,
        value.headerHash(),
        OfflineCanonicalHash.commitHeader(value));
  }

  /**
   * 对照其存储的规范哈希验证命令回执。
   *
   * @param value 要验证的命令回执
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyReceipt(
      OfflineMarketCommandReceiptV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMAND_RECEIPT,
        value.receiptHash(),
        OfflineCanonicalHash.commandReceipt(value));
  }

  /**
   * 对照其存储的规范哈希验证幂等条目。
   *
   * @param value 要验证的幂等条目
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyIdempotencyEntry(
      OfflineMarketIdempotencyEntryV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY,
        value.entryHash(),
        OfflineCanonicalHash.idempotencyEntry(value));
  }

  /**
   * 对照其存储的规范哈希验证幂等索引。
   *
   * @param value 要验证的幂等索引
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyIdempotencyIndex(
      OfflineMarketIdempotencyIndexV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_INDEX,
        value.idempotencyIndexHash(),
        OfflineCanonicalHash.idempotencyIndex(value));
  }

  /**
   * 对照其存储的规范哈希验证已发布的根。
   *
   * @param value 要验证的已发布根
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyRoot(OfflineMarketRootV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT,
        value.rootHash(),
        OfflineCanonicalHash.root(value));
  }

  /**
   * 对照其存储的规范哈希验证已完成哈希的候选对象。
   *
   * @param value 要验证的候选对象
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyCandidate(
      OfflineMarketCandidateV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_MARKET_CANDIDATE,
        value.candidateHash(),
        OfflineCanonicalHash.candidate(value));
  }

  /**
   * 对照其存储的规范哈希验证根发布请求。
   *
   * @param value 要验证的根发布请求
   * @return 不可变的对象本地验证结果
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果存储的或重新计算的哈希违反哈希契约
   */
  public static OfflineMarketObjectHashVerificationResultV1 verifyRootPublishRequest(
      OfflineMarketRootPublishRequestV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(
        OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT_PUBLISH_REQUEST,
        value.requestHash(),
        OfflineCanonicalHash.rootPublishRequest(value));
  }

  private static OfflineMarketObjectHashVerificationResultV1 verify(
      OfflineMarketObjectKindV1 objectKind,
      NonGenesisHashRefV1 storedHash,
      NonGenesisHashRefV1 recomputedHash) {
    NonGenesisHashRefV1 checkedStoredHash =
        new NonGenesisHashRefV1(Objects.requireNonNull(storedHash, "storedHash").value());
    NonGenesisHashRefV1 checkedRecomputedHash =
        new NonGenesisHashRefV1(Objects.requireNonNull(recomputedHash, "recomputedHash").value());
    OfflineMarketVerificationStatusV1 status =
        checkedStoredHash.value().equals(checkedRecomputedHash.value())
            ? OfflineMarketVerificationStatusV1.MATCH
            : OfflineMarketVerificationStatusV1.MISMATCH;
    return new OfflineMarketObjectHashVerificationResultV1(
        status,
        Objects.requireNonNull(objectKind, "objectKind"),
        checkedStoredHash,
        checkedRecomputedHash);
  }
}
