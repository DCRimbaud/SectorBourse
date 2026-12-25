/*
 * 职责：承载 Rust ABI155 已排序、去重并计算批次哈希的公司观察批次 DTO。
 * 边界：Java 只保存 canonical/source 顺序和显式哈希，不排序、不校验唯一性或重算哈希。
 */
package org.sectorbourse.contracts.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyObservationBatchCandidateV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyObservationBatchRequestV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyObservationBatchResultV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 由公司生命周期内核消费的不可变规范化扫描批次。 */
public final class CompanyObservationBatchV1 {
  private final String scanId;
  private final String idempotencyKey;
  private final long captureSequence;
  private final long gameDay;
  private final CompanyScanStatus scanStatus;
  private final boolean adapterEnabled;
  private final boolean baselineReady;
  private final long environmentGeneration;
  private final String sourceObservationHash;
  private final List<CompanyMarketObservationV1> observations;
  private final List<CompanyMarketObservationV1> hashObservations;
  private final Set<String> deletionEvidenceMarketIds;

  /** 通过 ABI155 规范化、排序并校验唯一市场实例。 */
  public CompanyObservationBatchV1(
      String scanId,
      String idempotencyKey,
      long captureSequence,
      long gameDay,
      CompanyScanStatus scanStatus,
      boolean adapterEnabled,
      boolean baselineReady,
      long environmentGeneration,
      String sourceObservationHash,
      List<CompanyMarketObservationV1> observations,
      Set<String> deletionEvidenceMarketIds) {
    this(
        project(
            "CREATE",
            candidate(
                scanId,
                idempotencyKey,
                captureSequence,
                gameDay,
                scanStatus,
                adapterEnabled,
                baselineReady,
                environmentGeneration,
                sourceObservationHash,
                observations,
                deletionEvidenceMarketIds,
                false)));
  }

  /** 通过 ABI155 规范化并保留旧批次哈希顺序。 */
  public CompanyObservationBatchV1(
      String scanId,
      String idempotencyKey,
      long captureSequence,
      long gameDay,
      CompanyScanStatus scanStatus,
      boolean adapterEnabled,
      boolean baselineReady,
      long environmentGeneration,
      String sourceObservationHash,
      List<CompanyMarketObservationV1> observations,
      Set<String> deletionEvidenceMarketIds,
      boolean preserveInputOrderForHash) {
    this(
        project(
            preserveInputOrderForHash ? "RESTORE" : "CREATE",
            candidate(
                scanId,
                idempotencyKey,
                captureSequence,
                gameDay,
                scanStatus,
                adapterEnabled,
                baselineReady,
                environmentGeneration,
                sourceObservationHash,
                observations,
                deletionEvidenceMarketIds,
                preserveInputOrderForHash)));
  }

  private CompanyObservationBatchV1(
      SxbCompanyEconomyEquityClosureContractCompanyObservationBatchResultV1T result) {
    this.scanId = Objects.requireNonNull(result.getScanId(), "scanId");
    this.idempotencyKey = Objects.requireNonNull(result.getIdempotencyKey(), "idempotencyKey");
    this.captureSequence = result.getCaptureSequence();
    this.gameDay = result.getGameDay();
    this.scanStatus =
        CompanyScanStatus.valueOf(Objects.requireNonNull(result.getScanStatus(), "scanStatus"));
    this.adapterEnabled = result.getAdapterEnabled();
    this.baselineReady = result.getBaselineReady();
    this.environmentGeneration = result.getEnvironmentGeneration();
    this.sourceObservationHash =
        Objects.requireNonNull(result.getSourceObservationHash(), "sourceObservationHash");
    this.observations = decodeObservations(result.getObservations(), "observations");
    this.hashObservations =
        decodeObservations(result.getSourceObservations(), "sourceObservations");
    String[] deletion = result.getDeletionEvidenceMarketIds();
    if (deletion == null) {
      throw new IllegalStateException("deletionEvidenceMarketIds is missing");
    }
    Set<String> deletionSet = new LinkedHashSet<String>();
    for (String value : deletion) {
      deletionSet.add(Objects.requireNonNull(value, "deletionMarketId"));
    }
    this.deletionEvidenceMarketIds = Collections.unmodifiableSet(deletionSet);
  }

  /** 按 Rust 权威 wire 重建；规范化、排序与哈希仍经 ABI155 单源确认。 */
  public static CompanyObservationBatchV1 fromAuthoritativeFields(
      String scanId,
      String idempotencyKey,
      long captureSequence,
      long gameDay,
      CompanyScanStatus scanStatus,
      boolean adapterEnabled,
      boolean baselineReady,
      long environmentGeneration,
      String sourceObservationHash,
      List<CompanyMarketObservationV1> observations,
      Set<String> deletionEvidenceMarketIds) {
    return new CompanyObservationBatchV1(
        scanId,
        idempotencyKey,
        captureSequence,
        gameDay,
        scanStatus,
        adapterEnabled,
        baselineReady,
        environmentGeneration,
        sourceObservationHash,
        observations,
        deletionEvidenceMarketIds,
        true);
  }

  public String scanId() {
    return scanId;
  }

  public String idempotencyKey() {
    return idempotencyKey;
  }

  public long captureSequence() {
    return captureSequence;
  }

  public long gameDay() {
    return gameDay;
  }

  public CompanyScanStatus scanStatus() {
    return scanStatus;
  }

  public boolean adapterEnabled() {
    return adapterEnabled;
  }

  public boolean baselineReady() {
    return baselineReady;
  }

  public long environmentGeneration() {
    return environmentGeneration;
  }

  public String sourceObservationHash() {
    return sourceObservationHash;
  }

  public List<CompanyMarketObservationV1> observations() {
    return Collections.unmodifiableList(new ArrayList<CompanyMarketObservationV1>(observations));
  }

  public List<CompanyMarketObservationV1> sourceObservationsForPersistence() {
    return Collections.unmodifiableList(
        new ArrayList<CompanyMarketObservationV1>(rawHashObservations()));
  }

  List<CompanyMarketObservationV1> rawHashObservations() {
    return hashObservations;
  }

  static CompanyObservationBatchV1 fromWire(
      SxbCompanyEconomyEquityClosureContractCompanyObservationBatchResultV1T source) {
    return new CompanyObservationBatchV1(source);
  }

  static SxbCompanyEconomyEquityClosureContractCompanyObservationBatchCandidateV1T
      encodeWireCandidate(CompanyObservationBatchV1 value) {
    return candidate(
        value.scanId(),
        value.idempotencyKey(),
        value.captureSequence(),
        value.gameDay(),
        value.scanStatus(),
        value.adapterEnabled(),
        value.baselineReady(),
        value.environmentGeneration(),
        value.sourceObservationHash(),
        value.sourceObservationsForPersistence(),
        value.deletionEvidenceMarketIds(),
        true);
  }

  public Set<String> deletionEvidenceMarketIds() {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(deletionEvidenceMarketIds));
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompanyObservationBatchV1)) {
      return false;
    }
    CompanyObservationBatchV1 that = (CompanyObservationBatchV1) other;
    return captureSequence == that.captureSequence
        && gameDay == that.gameDay
        && adapterEnabled == that.adapterEnabled
        && baselineReady == that.baselineReady
        && environmentGeneration == that.environmentGeneration
        && scanId.equals(that.scanId)
        && idempotencyKey.equals(that.idempotencyKey)
        && scanStatus == that.scanStatus
        && sourceObservationHash.equals(that.sourceObservationHash)
        && observations.equals(that.observations)
        && deletionEvidenceMarketIds.equals(that.deletionEvidenceMarketIds);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        scanId,
        idempotencyKey,
        captureSequence,
        gameDay,
        scanStatus,
        adapterEnabled,
        baselineReady,
        environmentGeneration,
        sourceObservationHash,
        observations,
        deletionEvidenceMarketIds);
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyObservationBatchCandidateV1T
      candidate(
          String scanId,
          String idempotencyKey,
          long captureSequence,
          long gameDay,
          CompanyScanStatus scanStatus,
          boolean adapterEnabled,
          boolean baselineReady,
          long environmentGeneration,
          String sourceObservationHash,
          List<CompanyMarketObservationV1> observations,
          Set<String> deletionEvidenceMarketIds,
          boolean preserveInputOrder) {
    Objects.requireNonNull(observations, "observations");
    Objects.requireNonNull(deletionEvidenceMarketIds, "deletionEvidenceMarketIds");
    SxbCompanyEconomyEquityClosureContractCompanyObservationBatchCandidateV1T target =
        new SxbCompanyEconomyEquityClosureContractCompanyObservationBatchCandidateV1T();
    target.setScanId(Objects.requireNonNull(scanId, "scanId"));
    target.setIdempotencyKey(Objects.requireNonNull(idempotencyKey, "idempotencyKey"));
    target.setCaptureSequence(captureSequence);
    target.setGameDay(gameDay);
    target.setScanStatus(Objects.requireNonNull(scanStatus, "scanStatus").name());
    target.setAdapterEnabled(adapterEnabled);
    target.setBaselineReady(baselineReady);
    target.setEnvironmentGeneration(environmentGeneration);
    target.setSourceObservationHash(
        Objects.requireNonNull(sourceObservationHash, "sourceObservationHash"));
    SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T[] encoded =
        new SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T[observations.size()];
    for (int index = 0; index < encoded.length; index++) {
      encoded[index] =
          encodeObservation(Objects.requireNonNull(observations.get(index), "observation"));
    }
    target.setObservations(encoded);
    target.setDeletionEvidenceMarketIds(deletionEvidenceMarketIds.toArray(new String[0]));
    target.setPreserveInputOrderForHash(preserveInputOrder);
    return target;
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyObservationBatchResultV1T project(
      String operation,
      SxbCompanyEconomyEquityClosureContractCompanyObservationBatchCandidateV1T candidate) {
    SxbCompanyEconomyEquityClosureContractCompanyObservationBatchRequestV1T payload =
        new SxbCompanyEconomyEquityClosureContractCompanyObservationBatchRequestV1T();
    payload.setOperation(Objects.requireNonNull(operation, "operation"));
    payload.setBatch(candidate);
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        CompanyEconomyEquityContractProtocolV1.request("COMPANY_OBSERVATION_BATCH");
    request.setCompanyObservationBatch(payload);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getObservationBatch() == null) {
      throw new IllegalStateException("company observation batch projection is missing");
    }
    return result.getObservationBatch();
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T
      encodeObservation(CompanyMarketObservationV1 source) {
    SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T target =
        new SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T();
    target.setMarketId(source.marketId());
    target.setMarketInstanceId(source.marketInstanceId());
    target.setMarketFingerprintHash(source.marketFingerprintHash());
    target.setOwnerFactionId(source.ownerFactionId().orElse(null));
    target.setOwnership(source.ownership().name());
    target.setVisibility(source.visibility().name());
    target.setNormalizedSector(source.normalizedSector());
    target.setSectorClassified(source.sectorClassified());
    target.setCoveragePpm(source.coverage().ppm());
    target.setEconomicFlowProxy(source.economicFlowProxy());
    target.setAssetProxy(source.assetProxy());
    target.setReadable(source.readable());
    target.setActiveEconomy(source.activeEconomy());
    target.setMarketGeneration(source.marketGeneration());
    target.setReplacementEvidence(source.replacementEvidence());
    return target;
  }

  private static List<CompanyMarketObservationV1> decodeObservations(
      SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T[] source, String label) {
    if (source == null) {
      throw new IllegalStateException(label + " is missing");
    }
    List<CompanyMarketObservationV1> output =
        new ArrayList<CompanyMarketObservationV1>(source.length);
    for (SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T item : source) {
      if (item == null) {
        throw new IllegalStateException(label + " item is missing");
      }
      output.add(
          CompanyMarketObservationV1.fromAuthoritativeFields(
              item.getMarketId(),
              item.getMarketInstanceId(),
              item.getMarketFingerprintHash(),
              Optional.ofNullable(item.getOwnerFactionId()),
              CompanyMarketOwnership.valueOf(item.getOwnership()),
              CompanyMarketVisibility.valueOf(item.getVisibility()),
              item.getNormalizedSector(),
              item.getSectorClassified(),
              org.sectorbourse.contracts.market.RatePpm.fromAuthoritativePpm(item.getCoveragePpm()),
              item.getEconomicFlowProxy(),
              item.getAssetProxy(),
              item.getReadable(),
              item.getActiveEconomy(),
              item.getMarketGeneration(),
              item.getReplacementEvidence()));
    }
    return Collections.unmodifiableList(output);
  }
}
