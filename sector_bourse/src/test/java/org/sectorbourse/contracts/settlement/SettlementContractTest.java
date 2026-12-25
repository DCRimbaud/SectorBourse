/*
 * 测试职责：验证结算 DTO 只映射 ABI156 生成响应，不在 Java 保留哈希或校验状态机。
 * 失败诊断方向：哈希或排序失配检查 Rust owner；Java 行为失配检查协议字段映射。
 */
package org.sectorbourse.contracts.settlement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.ContractClosureTestTransportV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbContractClosureHashResponseV1T;
import sxb.protocol.SxbContractClosurePriceRecordRequestV1T;
import sxb.protocol.SxbContractClosurePriceRecordResponseV1T;
import sxb.protocol.SxbContractClosurePriceSampleDataV1T;
import sxb.protocol.SxbContractClosureRequestBodyV1KindV1;
import sxb.protocol.SxbContractClosureResponseBodyV1KindV1;
import sxb.protocol.SxbContractClosureResponseBodyV1T;
import sxb.protocol.SxbOp156ProjectContractClosureResultV1T;

/** 针对终止定价、计划证据与 ABI156 薄映射的契约测试。 */
class SettlementContractTest {
  @BeforeEach
  void bindFrozenResponder() {
    ContractClosureTestTransportV1.useResponder(SettlementContractTest::respond);
  }

  @Test
  void stockPolicyDefaultsToTenCertifiedClosesAndMapsRustHash() {
    TerminationReferencePricePolicyV1 policy =
        TerminationReferencePricePolicyV1.stockDefaultV1("stock-default", 1, Price.ofRaw(1L));
    TerminationReferencePricePolicyV1 same =
        TerminationReferencePricePolicyV1.stockDefaultV1("stock-default", 1, Price.ofRaw(1L));

    assertEquals(10, policy.targetWindowDays());
    assertEquals(10, policy.minimumCertifiedDays());
    assertEquals(3, policy.maxLatestSnapshotAgeDays());
    assertEquals(10, policy.maxDeferredCollectionDays());
    assertEquals(sha('d'), policy.policyHash());
    assertEquals(policy.policyHash(), same.policyHash());
    assertEquals(policy.policyHash(), SettlementHashV1.recomputeTerminationPricePolicyHash(policy));
  }

  @Test
  void deferredAndCertifiedRecordsPreserveABIProjectionAndDistinctHashes() {
    TerminationReferencePricePolicyV1 policy =
        TerminationReferencePricePolicyV1.stockDefaultV1("stock-default", 1, Price.ofRaw(1L));
    List<TerminationPriceSampleV1> samples = new ArrayList<TerminationPriceSampleV1>();
    for (long day = 1L; day <= 10L; day++) {
      samples.add(
          new TerminationPriceSampleV1(
              "close-" + day,
              day,
              Price.ofRaw(1000000L),
              Price.ofRaw(1000000L),
              RatePpm.ofUnitInterval(100000L),
              sha('a'),
              TerminationPriceSampleStatusV1.CERTIFIED));
    }
    String windowHash = SettlementHashV1.recomputeSampleWindowHash(samples, 10L, policy);
    assertEquals(sha('e'), windowHash);
    TerminationPriceRecordV1 deferred =
        record(
            1,
            "record-1",
            null,
            samples,
            windowHash,
            null,
            null,
            TerminationPriceStatusV1.DEFERRED,
            TerminationPriceReasonCodeV1.SAMPLE_INSUFFICIENT,
            -1L);
    TerminationPriceRecordV1 certified =
        record(
            2,
            "record-2",
            "record-1",
            samples,
            windowHash,
            Price.ofRaw(1000000L),
            TerminationReferenceBasisV1.OBSERVED_WINDOW,
            TerminationPriceStatusV1.CERTIFIED,
            TerminationPriceReasonCodeV1.CERTIFIED,
            10L);

    assertTrue(!deferred.certifiedMedian().isPresent());
    assertTrue(certified.certifiedMedian().isPresent());
    assertEquals("record-1", certified.supersedesRecordId().get());
    assertNotEquals(deferred.recordHash(), certified.recordHash());
    assertEquals(sha('1'), deferred.recordHash());
    assertEquals(sha('2'), certified.recordHash());
    assertEquals(deferred.recordHash(), SettlementHashV1.recomputePriceRecordHash(deferred));
    assertEquals(certified.recordHash(), SettlementHashV1.recomputePriceRecordHash(certified));
  }

  @Test
  void invalidFeeAndCommandFieldsAreRejectedByRustBoundary() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminationFeePolicyV1(
                "fee",
                1,
                RatePpm.ofUnitInterval(1L),
                Money.ofMinorUnits(-10_000L),
                RateBps.ofMinorUnits(0L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminationSettlementCommandV1(
                "key",
                "account",
                "company",
                "equity:a",
                "plan",
                "quote",
                sha('c'),
                sha('a'),
                sha('b'),
                org.sectorbourse.contracts.persistence.GenerationId.of(1L),
                -1L,
                1L));
  }

  private static ResponseEnvelopeV1T respond(
      sxb.protocol.SxbOp156ProjectContractClosureRequestV1T request) {
    switch (request.getAction().getKind()) {
      case SxbContractClosureRequestBodyV1KindV1.ReferencePricePolicy:
        return hash(sha('d'));
      case SxbContractClosureRequestBodyV1KindV1.SampleWindowHash:
        return hash(sha('e'));
      case SxbContractClosureRequestBodyV1KindV1.PriceSample:
        return projected(
            SxbContractClosureResponseBodyV1KindV1.PriceSample,
            body -> body.setPriceSampleResponse(request.getAction().getPriceSampleRequest()));
      case SxbContractClosureRequestBodyV1KindV1.PriceRecord:
        SxbContractClosurePriceRecordRequestV1T record =
            request.getAction().getPriceRecordRequest();
        SxbContractClosurePriceRecordResponseV1T response =
            new SxbContractClosurePriceRecordResponseV1T();
        response.setRecordHash("DEFERRED".equals(record.getStatus()) ? sha('1') : sha('2'));
        SxbContractClosurePriceSampleDataV1T[] samples = record.getSelectedSamples();
        response.setSelectedSamples(
            samples == null ? new SxbContractClosurePriceSampleDataV1T[0] : samples);
        return projected(
            SxbContractClosureResponseBodyV1KindV1.PriceRecord,
            body -> body.setPriceRecordResponse(response));
      case SxbContractClosureRequestBodyV1KindV1.FeePolicy:
        if (request.getAction().getFeePolicyRequest().getFixedFeeMinorUnits() < 0L) {
          return invalid();
        }
        return hash(sha('f'));
      case SxbContractClosureRequestBodyV1KindV1.SettlementCommand:
        if (request.getAction().getSettlementCommandRequest().getSettlementGameDay() < 0L) {
          return invalid();
        }
        return hash(sha('3'));
      default:
        throw new IllegalStateException("unexpected ABI156 kind " + request.getAction().getKind());
    }
  }

  private static ResponseEnvelopeV1T hash(String value) {
    SxbContractClosureHashResponseV1T response = new SxbContractClosureHashResponseV1T();
    response.setValue(value);
    return projected(
        SxbContractClosureResponseBodyV1KindV1.Hash, body -> body.setHashResponse(response));
  }

  private static ResponseEnvelopeV1T projected(
      int kind, java.util.function.Consumer<SxbContractClosureResponseBodyV1T> setter) {
    SxbContractClosureResponseBodyV1T body = new SxbContractClosureResponseBodyV1T();
    body.setKind(kind);
    setter.accept(body);
    SxbOp156ProjectContractClosureResultV1T result = new SxbOp156ProjectContractClosureResultV1T();
    result.setResult(body);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.PROJECT_CONTRACT_CLOSURE, LiveStatus.PROJECTED, null, result);
  }

  private static ResponseEnvelopeV1T invalid() {
    ResponseEnvelopeV1T response =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.PROJECT_CONTRACT_CLOSURE,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp156ProjectContractClosureResultV1T());
    response.setDiagnosticCode("SXB-CONTRACT-CLOSURE-INVALID");
    return response;
  }

  private static TerminationPriceRecordV1 record(
      int version,
      String recordId,
      String supersedes,
      List<TerminationPriceSampleV1> samples,
      String sampleWindowHash,
      Price median,
      TerminationReferenceBasisV1 basis,
      TerminationPriceStatusV1 status,
      TerminationPriceReasonCodeV1 reason,
      long certifiedTick) {
    return new TerminationPriceRecordV1(
        "series",
        version,
        recordId,
        "series|v" + version,
        "equity:a",
        "event-a",
        TerminationKindV1.STOCK_DELIST,
        TerminationValueKindV1.OFFICIAL_CLOSE,
        10L,
        10L,
        10,
        10,
        3,
        10,
        Price.ofRaw(1L),
        "policy",
        1,
        sha('b'),
        "official-close-median-v1",
        TerminationMedianRuleV1.AVERAGE_CENTER,
        samples,
        sampleWindowHash,
        median,
        basis,
        1L,
        status,
        reason,
        supersedes,
        1L,
        certifiedTick);
  }

  private static String sha(char value) {
    StringBuilder builder = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      builder.append(value);
    }
    return builder.toString();
  }
}
