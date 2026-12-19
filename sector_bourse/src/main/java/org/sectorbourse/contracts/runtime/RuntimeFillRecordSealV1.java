/*
 * 职责：为一条已提交 fill 生成不可变封条，保留索引身份、完整记录摘要与前后市场状态摘要。
 * 边界：只读并核验已签发记录，不执行成交、不替代完整记录校验，也不自动裁剪历史。
 * 失败语义：记录身份互相矛盾或摘要非法时拒绝构造，不补造字段或忽略差异。
 */
package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;

/** 已提交 fill 的确定性审计与幂等锚点；供后续有界历史归档引用。 */
public final class RuntimeFillRecordSealV1 {
  /** 封条合同版本。 */
  public static final int SCHEMA_VERSION = 1;

  private static final String RECORD_DIGEST_DOMAIN =
      "SECTOR_BOURSE_RUNTIME_FILL_RECORD_SEAL_RECORD_V1";
  private static final String MARKET_STATE_DIGEST_DOMAIN =
      "SECTOR_BOURSE_RUNTIME_FILL_RECORD_SEAL_MARKET_STATE_V1";
  private static final String CANONICAL_HASH_DOMAIN =
      "SECTOR_BOURSE_RUNTIME_FILL_RECORD_SEAL_CANONICAL_V1";

  private final String fillId;
  private final String accountId;
  private final String generationId;
  private final String journalIdempotencyKey;
  private final String ledgerTransactionId;
  private final String ledgerStagingTokenId;
  private final String instrumentId;
  private final long dayId;
  private final long tick;
  private final String impactTransitionPolicyHash;
  private final String recordDigest;
  private final String beforeMarketStateDigest;
  private final String afterMarketStateDigest;

  private RuntimeFillRecordSealV1(
      String fillId,
      String accountId,
      String generationId,
      String journalIdempotencyKey,
      String ledgerTransactionId,
      String ledgerStagingTokenId,
      String instrumentId,
      long dayId,
      long tick,
      String impactTransitionPolicyHash,
      String recordDigest,
      String beforeMarketStateDigest,
      String afterMarketStateDigest) {
    this.fillId = RuntimeSnapshotText.requireIdentifier(fillId, "fillId", 128);
    this.accountId = RuntimeSnapshotText.requireIdentifier(accountId, "accountId", 128);
    this.generationId = RuntimeSnapshotText.requireIdentifier(generationId, "generationId", 128);
    this.journalIdempotencyKey =
        RuntimeSnapshotText.requireIdentifier(journalIdempotencyKey, "journalIdempotencyKey", 128);
    this.ledgerTransactionId =
        RuntimeSnapshotText.requireIdentifier(ledgerTransactionId, "ledgerTransactionId", 128);
    this.ledgerStagingTokenId =
        RuntimeSnapshotText.requireIdentifier(ledgerStagingTokenId, "ledgerStagingTokenId", 128);
    this.instrumentId = RuntimeSnapshotText.requireIdentifier(instrumentId, "instrumentId", 128);
    if (dayId < 0L || tick < 0L) {
      throw new IllegalArgumentException("fill seal day and tick must be non-negative");
    }
    this.dayId = dayId;
    this.tick = tick;
    this.impactTransitionPolicyHash =
        RuntimeSnapshotText.requireSha256(impactTransitionPolicyHash, "impactTransitionPolicyHash");
    this.recordDigest = RuntimeSnapshotText.requireSha256(recordDigest, "recordDigest");
    this.beforeMarketStateDigest =
        RuntimeSnapshotText.requireSha256(beforeMarketStateDigest, "beforeMarketStateDigest");
    this.afterMarketStateDigest =
        RuntimeSnapshotText.requireSha256(afterMarketStateDigest, "afterMarketStateDigest");
  }

  /**
   * 从已提交记录生成封条。
   *
   * @param record 已签发的完整 fill 记录
   * @return 不可变封条
   */
  public static RuntimeFillRecordSealV1 from(FillStagedCommitRecordV1 record) {
    Objects.requireNonNull(record, "record");
    requireConsistent(record);
    return new RuntimeFillRecordSealV1(
        record.fillId(),
        record.accountId(),
        record.generationId().value(),
        record.journalEntry().journalIdempotencyKey(),
        record.ledgerTransaction().transactionId(),
        record.ledgerStagingTokenId(),
        record.intent().instrumentId(),
        record.attributionRecord().dayId(),
        record.attributionRecord().tick(),
        record.impactTransitionPolicyHash(),
        recordDigest(record),
        marketStateDigest(record.beforeMarketState()),
        marketStateDigest(record.afterMarketState()));
  }

  /**
   * 从已校验持久化字段恢复封条。
   *
   * <p>该入口只校验封条字段本身；完整记录承诺的匹配由持有原件时调用 {@link #matches} 完成，不能凭封条反推出原记录。
   */
  public static RuntimeFillRecordSealV1 restore(
      int schemaVersion,
      String fillId,
      String accountId,
      String generationId,
      String journalIdempotencyKey,
      String ledgerTransactionId,
      String ledgerStagingTokenId,
      String instrumentId,
      long dayId,
      long tick,
      String impactTransitionPolicyHash,
      String recordDigest,
      String beforeMarketStateDigest,
      String afterMarketStateDigest) {
    if (schemaVersion != SCHEMA_VERSION) {
      throw new IllegalArgumentException("fill record seal schema_version mismatch");
    }
    return new RuntimeFillRecordSealV1(
        fillId,
        accountId,
        generationId,
        journalIdempotencyKey,
        ledgerTransactionId,
        ledgerStagingTokenId,
        instrumentId,
        dayId,
        tick,
        impactTransitionPolicyHash,
        recordDigest,
        beforeMarketStateDigest,
        afterMarketStateDigest);
  }

  /** 核验候选记录的全部封条字段是否与原件一致。 */
  public boolean matches(FillStagedCommitRecordV1 candidate) {
    if (candidate == null) {
      return false;
    }
    return recordDigest.equals(recordDigest(candidate))
        && beforeMarketStateDigest.equals(marketStateDigest(candidate.beforeMarketState()))
        && afterMarketStateDigest.equals(marketStateDigest(candidate.afterMarketState()));
  }

  /** 返回合同版本。 */
  public int schemaVersion() {
    return SCHEMA_VERSION;
  }

  public String fillId() {
    return fillId;
  }

  public String accountId() {
    return accountId;
  }

  public String generationId() {
    return generationId;
  }

  public String journalIdempotencyKey() {
    return journalIdempotencyKey;
  }

  public String ledgerTransactionId() {
    return ledgerTransactionId;
  }

  public String ledgerStagingTokenId() {
    return ledgerStagingTokenId;
  }

  public String instrumentId() {
    return instrumentId;
  }

  public long dayId() {
    return dayId;
  }

  public long tick() {
    return tick;
  }

  public String impactTransitionPolicyHash() {
    return impactTransitionPolicyHash;
  }

  /** 返回完整记录规范字段摘要，不包含业务状态之外的环境输入。 */
  public String recordDigest() {
    return recordDigest;
  }

  /** 返回成交前市场组合摘要。 */
  public String beforeMarketStateDigest() {
    return beforeMarketStateDigest;
  }

  /** 返回成交后市场组合摘要。 */
  public String afterMarketStateDigest() {
    return afterMarketStateDigest;
  }

  /** 返回封条全部规范字段的域分离摘要。 */
  public String canonicalHash() {
    List<String> fields = new ArrayList<String>();
    fields.add(Integer.toString(SCHEMA_VERSION));
    fields.add(fillId);
    fields.add(accountId);
    fields.add(generationId);
    fields.add(journalIdempotencyKey);
    fields.add(ledgerTransactionId);
    fields.add(ledgerStagingTokenId);
    fields.add(instrumentId);
    fields.add(Long.toString(dayId));
    fields.add(Long.toString(tick));
    fields.add(impactTransitionPolicyHash);
    fields.add(recordDigest);
    fields.add(beforeMarketStateDigest);
    fields.add(afterMarketStateDigest);
    return RuntimeSnapshotDigest.sha256(
        CANONICAL_HASH_DOMAIN, fields.toArray(new String[fields.size()]));
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RuntimeFillRecordSealV1)) {
      return false;
    }
    RuntimeFillRecordSealV1 that = (RuntimeFillRecordSealV1) other;
    return dayId == that.dayId
        && tick == that.tick
        && fillId.equals(that.fillId)
        && accountId.equals(that.accountId)
        && generationId.equals(that.generationId)
        && journalIdempotencyKey.equals(that.journalIdempotencyKey)
        && ledgerTransactionId.equals(that.ledgerTransactionId)
        && ledgerStagingTokenId.equals(that.ledgerStagingTokenId)
        && instrumentId.equals(that.instrumentId)
        && impactTransitionPolicyHash.equals(that.impactTransitionPolicyHash)
        && recordDigest.equals(that.recordDigest)
        && beforeMarketStateDigest.equals(that.beforeMarketStateDigest)
        && afterMarketStateDigest.equals(that.afterMarketStateDigest);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        fillId,
        accountId,
        generationId,
        journalIdempotencyKey,
        ledgerTransactionId,
        ledgerStagingTokenId,
        instrumentId,
        Long.valueOf(dayId),
        Long.valueOf(tick),
        impactTransitionPolicyHash,
        recordDigest,
        beforeMarketStateDigest,
        afterMarketStateDigest);
  }

  private static String recordDigest(FillStagedCommitRecordV1 record) {
    List<String> fields = new ArrayList<String>();
    fields.add(Integer.toString(SCHEMA_VERSION));
    RuntimeFillSnapshotV1.appendRecord(fields, record);
    return RuntimeSnapshotDigest.sha256(
        RECORD_DIGEST_DOMAIN, fields.toArray(new String[fields.size()]));
  }

  private static String marketStateDigest(FillStagedCommitMarketStateV1 state) {
    List<String> fields = new ArrayList<String>();
    fields.add(Integer.toString(SCHEMA_VERSION));
    RuntimeFillSnapshotV1.appendMarketState(fields, state);
    return RuntimeSnapshotDigest.sha256(
        MARKET_STATE_DIGEST_DOMAIN, fields.toArray(new String[fields.size()]));
  }

  private static void requireConsistent(FillStagedCommitRecordV1 record) {
    FillStagedCommitMarketStateV1 before = record.beforeMarketState();
    FillStagedCommitMarketStateV1 after = record.afterMarketState();
    if (!record.accountId().equals(record.ledgerTransaction().accountId())
        || !record.generationId().value().equals(before.snapshot().generationId())
        || !record.generationId().value().equals(after.snapshot().generationId())
        || !record.intent().instrumentId().equals(before.snapshot().instrumentId())
        || !record.intent().instrumentId().equals(after.snapshot().instrumentId())
        || !record.intent().instrumentId().equals(record.attributionRecord().instrumentId())
        || record.attributionRecord().dayId() != before.snapshot().dayId()
        || record.attributionRecord().tick() != before.snapshot().tick()
        || record.attributionRecord().dayId() != after.snapshot().dayId()
        || record.attributionRecord().tick() != after.snapshot().tick()
        || !record.impactTransitionPolicyHash().equals(record.impactTransitionPolicy().policyHash())
        || !record.journalEntry().fillId().equals(record.fillId())
        || !record
            .journalEntry()
            .ledgerTransactionId()
            .equals(record.ledgerTransaction().transactionId())
        || !record
            .journalEntry()
            .participantImpactRecordId()
            .equals(record.attributionRecord().participantImpactRecordId())
        || !record.journalEntry().proposalId().equals(record.proposal().proposalId())) {
      throw new IllegalArgumentException("fill record seal fields are inconsistent");
    }
  }
}
