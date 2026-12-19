// 锁定 PXCI 指数值对象与类型化哈希证据的契约：策略、快照、命令、读模型、事件哈希均可重算复现。
// 保护不变量：读模型拒绝错误的成分集哈希、伪造的合格宇宙哈希、开放点缺失与部分覆盖时缺少宇宙哈希。
// 保护不变量：成分与快照拒绝零数量、重复公司或共享证券、权重与点位不一致的证据。
// 失败诊断方向：哈希不匹配说明规范化序列化漂移，验证器漏报说明防篡改校验被削弱。

package org.sectorbourse.contracts.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.account.CommittedMarketClockV1;
import org.sectorbourse.contracts.account.MarkPriceQuoteV1;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RatePpm;

/** 不可变 PXCI 值与类型化哈希证据的契约测试。 */
class IndexContractTest {
  @Test
  void typedHashesRoundTripForPolicySnapshotCommandReadModelAndEvent() {
    IndexPolicyV1 policy = policy();
    IndexConstituentSnapshotV1 snapshot = snapshot(1L, Arrays.asList(input("company-a", 10L)));
    IndexConstituentV1 constituent = constituent("company-a", "equity:a", 10L, 100000L);
    IndexReadModelV1 state = state(1L, 3L, constituent, 1000000L);
    IndexUpdateCommandV1 command =
        command(
            "key",
            1L,
            new CommittedMarketClockV1(Collections.singletonList(quote("equity:a", 1L, 100000L))));
    IndexEventV1 event =
        new IndexEventV1(
            IndexHashV1.eventId("key", command.commandHash()),
            "key",
            IndexPolicyV1.PXCI_INDEX_ID,
            Optional.<IndexReadModelV1>empty(),
            state,
            1L,
            3L,
            IndexReasonCodeV1.LEVEL_UPDATED,
            policy.policyHash());

    assertEquals(policy.policyHash(), IndexHashV1.recomputePolicyHash(policy));
    assertEquals(snapshot.snapshotHash(), IndexHashV1.recomputeSnapshotHash(snapshot));
    assertEquals(command.commandHash(), IndexHashV1.recomputeCommandHash(command));
    assertEquals(
        state.constituentSetHash(), IndexHashV1.recomputeConstituentSetHash(state.constituents()));
    assertEquals(state.readModelHash(), IndexHashV1.recomputeReadModelHash(state));
    IndexReadModelV1 partialCoverage =
        new IndexReadModelV1(
            IndexPolicyV1.PXCI_INDEX_ID,
            IndexLevel.ofRaw(1000000L),
            IndexStatus.DEGRADED,
            state.level(),
            state.divisor(),
            state.totalFreeFloatMarketCapRaw(),
            state.constituents(),
            state.constituentSetHash(),
            state.gameDay(),
            state.marketTick(),
            state.clockHash(),
            state.sourceHash(),
            state.policyHash(),
            0,
            2,
            1,
            RatePpm.ofUnitInterval(500000L),
            IndexHashV1.recomputeEligibleUniverseHash(
                Arrays.asList(input("company-a", 10L), input("company-b", 10L))));
    assertNotEquals(state.readModelHash(), partialCoverage.readModelHash());
    assertEquals(event.eventHash(), IndexHashV1.recomputeEventHash(event));
    assertTrue(IndexHashVerifierV1.policyMatches(policy));
    assertTrue(IndexHashVerifierV1.snapshotMatches(snapshot));
    assertTrue(IndexHashVerifierV1.commandMatches(command));
    assertTrue(IndexHashVerifierV1.readModelMatches(state));
    assertTrue(IndexHashVerifierV1.eventMatches(event));
  }

  @Test
  void readModelRejectsWrongConstituentSetHashAndOpenPoint() {
    IndexConstituentV1 constituent = constituent("company-a", "equity:a", 10L, 100000L);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndexReadModelV1(
                IndexPolicyV1.PXCI_INDEX_ID,
                IndexStatus.ACTIVE,
                Optional.of(IndexLevel.ofRaw(1000000L)),
                Optional.of(Divisor.ofRaw(1000000L)),
                Optional.of(1000000L),
                Collections.singletonList(constituent),
                sha('f'),
                1L,
                3L,
                sha('d'),
                sha('e'),
                policy().policyHash(),
                0));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndexReadModelV1(
                IndexPolicyV1.PXCI_INDEX_ID,
                IndexStatus.ACTIVE,
                Optional.<IndexLevel>empty(),
                Optional.<Divisor>empty(),
                Optional.<Long>empty(),
                Collections.<IndexConstituentV1>emptyList(),
                IndexHashV1.recomputeConstituentSetHash(
                    Collections.<IndexConstituentV1>emptyList()),
                1L,
                3L,
                sha('d'),
                sha('e'),
                policy().policyHash(),
                0));
  }

  @Test
  void readModelRejectsForgedUniverseHash() {
    IndexConstituentV1 constituent = constituent("company-a", "equity:a", 10L, 100000L);
    List<IndexConstituentV1> constituents = Collections.singletonList(constituent);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndexReadModelV1(
                IndexPolicyV1.PXCI_INDEX_ID,
                IndexLevel.ofRaw(IndexLevel.SCALE),
                IndexStatus.ACTIVE,
                Optional.of(IndexLevel.ofRaw(1000000L)),
                Optional.of(Divisor.ofRaw(1000000L)),
                Optional.of(1000000L),
                constituents,
                IndexHashV1.recomputeConstituentSetHash(constituents),
                1L,
                3L,
                sha('d'),
                sha('e'),
                policy().policyHash(),
                0,
                1,
                1,
                RatePpm.ofUnitInterval(1000000L),
                sha('f')));

    List<IndexConstituentV1> none = Collections.emptyList();
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndexReadModelV1(
                IndexPolicyV1.PXCI_INDEX_ID,
                IndexLevel.ofRaw(IndexLevel.SCALE),
                IndexStatus.DEGRADED,
                Optional.<IndexLevel>empty(),
                Optional.<Divisor>empty(),
                Optional.<Long>empty(),
                none,
                IndexHashV1.recomputeConstituentSetHash(none),
                1L,
                3L,
                sha('d'),
                sha('e'),
                policy().policyHash(),
                0,
                0,
                0,
                RatePpm.ofUnitInterval(0L),
                sha('f')));
  }

  @Test
  void partialReadModelRequiresExplicitEligibleUniverseHash() {
    IndexConstituentV1 constituent = constituent("company-a", "equity:a", 10L, 100000L);
    List<IndexConstituentV1> constituents = Collections.singletonList(constituent);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndexReadModelV1(
                IndexPolicyV1.PXCI_INDEX_ID,
                IndexLevel.ofRaw(IndexLevel.SCALE),
                IndexStatus.DEGRADED,
                Optional.of(IndexLevel.ofRaw(1000000L)),
                Optional.of(Divisor.ofRaw(1000000L)),
                Optional.of(1000000L),
                constituents,
                IndexHashV1.recomputeConstituentSetHash(constituents),
                1L,
                3L,
                sha('d'),
                sha('e'),
                policy().policyHash(),
                0,
                2,
                1,
                RatePpm.ofUnitInterval(500000L)));
  }

  @Test
  void constituentAndSnapshotRejectInvalidEvidence() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndexConstituentV1(
                "company-a",
                "equity:a",
                Quantity.ofUnits(0L),
                Price.ofRaw(100000L),
                1000000L,
                RatePpm.ofUnitInterval(1000000L),
                sha('a'),
                sha('b')));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndexConstituentSnapshotV1(
                IndexPolicyV1.PXCI_INDEX_ID,
                1L,
                true,
                sha('a'),
                Arrays.asList(input("company-a", 1L), input("company-a", 2L))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndexConstituentSnapshotV1(
                IndexPolicyV1.PXCI_INDEX_ID,
                1L,
                true,
                sha('a'),
                Arrays.asList(
                    input("company-a", "equity:shared", 1L),
                    input("company-b", "equity:shared", 2L))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndexConstituentV1(
                "company-a",
                "equity:a",
                Quantity.ofUnits(10L),
                Price.ofRaw(100000L),
                999999L,
                RatePpm.ofUnitInterval(1000000L),
                sha('a'),
                sha('b')));
  }

  @Test
  void readModelRejectsCanonicalWeightAndLevelMismatch() {
    IndexConstituentV1 wrongWeight =
        new IndexConstituentV1(
            "company-a",
            "equity:a",
            Quantity.ofUnits(10L),
            Price.ofRaw(100000L),
            1000000L,
            RatePpm.ofUnitInterval(1L),
            sha('a'),
            sha('b'));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndexReadModelV1(
                IndexPolicyV1.PXCI_INDEX_ID,
                IndexStatus.ACTIVE,
                Optional.of(IndexLevel.ofRaw(1000000L)),
                Optional.of(Divisor.ofRaw(1000000L)),
                Optional.of(1000000L),
                Collections.singletonList(wrongWeight),
                IndexHashV1.recomputeConstituentSetHash(Collections.singletonList(wrongWeight)),
                1L,
                3L,
                sha('d'),
                sha('e'),
                policy().policyHash(),
                0));

    IndexConstituentV1 correctWeight = constituent("company-a", "equity:a", 10L, 100000L);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndexReadModelV1(
                IndexPolicyV1.PXCI_INDEX_ID,
                IndexStatus.ACTIVE,
                Optional.of(IndexLevel.ofRaw(1L)),
                Optional.of(Divisor.ofRaw(1000000L)),
                Optional.of(1000000L),
                Collections.singletonList(correctWeight),
                IndexHashV1.recomputeConstituentSetHash(Collections.singletonList(correctWeight)),
                1L,
                3L,
                sha('d'),
                sha('e'),
                policy().policyHash(),
                0));
  }

  @Test
  void readModelRejectsDuplicateInstrumentIdentities() {
    IndexConstituentV1 first = constituent("company-a", "equity:shared", 10L, 100000L);
    IndexConstituentV1 second = constituent("company-b", "equity:shared", 10L, 100000L);
    List<IndexConstituentV1> constituents = Arrays.asList(first, second);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndexReadModelV1(
                IndexPolicyV1.PXCI_INDEX_ID,
                IndexStatus.ACTIVE,
                Optional.of(IndexLevel.ofRaw(2000000L)),
                Optional.of(Divisor.ofRaw(1000000L)),
                Optional.of(2000000L),
                constituents,
                IndexHashV1.recomputeConstituentSetHash(constituents),
                1L,
                3L,
                sha('d'),
                sha('e'),
                policy().policyHash(),
                0));
  }

  @Test
  void resultFactoriesEnforceStructuredReasonsAndPublishedEvidence() {
    assertThrows(NullPointerException.class, () -> IndexUpdateResultV1.unavailable(null));
    assertFalse(
        IndexUpdateResultV1.rejected(IndexReasonCodeV1.INVALID_COMMAND).readModel().isPresent());
    assertEquals(IndexMutationStatusV1.CONFLICT, IndexUpdateResultV1.conflict().status());
  }

  @Test
  void hashesAreSensitiveToPolicyQuoteCompanyStateAndPointEvidence() {
    IndexPolicyV1 firstPolicy = policy();
    IndexPolicyV1 secondPolicy =
        new IndexPolicyV1(
            1,
            1,
            IndexPolicyV1.PXCI_INDEX_ID,
            IndexLevel.ofRaw(1000000L),
            Divisor.ofRaw(1000000L),
            ObservationQuality.VALID,
            HistoryMaturity.MATURE,
            2);
    assertNotEquals(firstPolicy.policyHash(), secondPolicy.policyHash());

    IndexConstituentSnapshotV1 firstSnapshot =
        snapshot(1L, Collections.singletonList(input("company-a", 10L, sha('b'), sha('c'))));
    IndexConstituentSnapshotV1 secondSnapshot =
        snapshot(1L, Collections.singletonList(input("company-a", 10L, sha('f'), sha('c'))));
    assertNotEquals(firstSnapshot.snapshotHash(), secondSnapshot.snapshotHash());

    IndexConstituentV1 firstConstituent = constituent("company-a", "equity:a", 10L, 100000L);
    IndexConstituentV1 secondConstituent =
        new IndexConstituentV1(
            "company-a",
            "equity:a",
            Quantity.ofUnits(10L),
            Price.ofRaw(200000L),
            2000000L,
            RatePpm.ofUnitInterval(1000000L),
            sha('d'),
            sha('e'));
    assertNotEquals(
        IndexHashV1.recomputeConstituentSetHash(Collections.singletonList(firstConstituent)),
        IndexHashV1.recomputeConstituentSetHash(Collections.singletonList(secondConstituent)));

    CommittedMarketClockV1 firstClock = clock(quote("equity:a", 1L, 100000L));
    CommittedMarketClockV1 secondClock = clock(quote("equity:a", 2L, 100000L));
    assertNotEquals(
        command("first", 1L, firstClock).commandHash(),
        command("first", 1L, secondClock).commandHash());

    assertNotEquals(
        state(1L, 3L, firstConstituent, 1000000L, sha('a')).readModelHash(),
        state(1L, 3L, firstConstituent, 1000000L, sha('f')).readModelHash());
  }

  @Test
  void eligibleUniverseHashIsCanonicalAndSensitiveToStructureAndFreeFloat() {
    IndexConstituentInputV1 companyA = input("company-a", "equity:a", 10L);
    IndexConstituentInputV1 companyB = input("company-b", "equity:b", 10L);
    String expected = IndexHashV1.recomputeEligibleUniverseHash(Arrays.asList(companyA, companyB));

    assertEquals(
        expected, IndexHashV1.recomputeEligibleUniverseHash(Arrays.asList(companyB, companyA)));
    assertTrue(
        IndexHashVerifierV1.eligibleUniverseMatches(Arrays.asList(companyA, companyB), expected));
    assertNotEquals(
        expected,
        IndexHashV1.recomputeEligibleUniverseHash(
            Arrays.asList(companyA, input("company-b", "equity:b", 20L))));
    assertNotEquals(
        expected,
        IndexHashV1.recomputeEligibleUniverseHash(
            Arrays.asList(companyA, input("company-b", "equity:other", 10L))));
  }

  @Test
  void readModelHashBindsUniverseIdentityWhenCoveredSetMatches() {
    IndexConstituentV1 companyA = constituent("company-a", "equity:a", 10L, 100000L);
    List<IndexConstituentV1> covered = Collections.singletonList(companyA);
    IndexReadModelV1 first =
        partialState(
            covered,
            IndexHashV1.recomputeEligibleUniverseHash(
                Arrays.asList(input("company-a", 10L), input("company-b", 10L))));
    IndexReadModelV1 second =
        partialState(
            covered,
            IndexHashV1.recomputeEligibleUniverseHash(
                Arrays.asList(input("company-a", 10L), input("company-c", 10L))));

    assertNotEquals(first.readModelHash(), second.readModelHash());
    assertTrue(IndexHashVerifierV1.readModelMatches(first));
    assertTrue(IndexHashVerifierV1.readModelMatches(second));
  }

  @Test
  void degradedEventsMayObserveAfterFrozenPointTime() {
    IndexConstituentV1 constituent = constituent("company-a", "equity:a", 10L, 100000L);
    IndexReadModelV1 frozen =
        new IndexReadModelV1(
            IndexPolicyV1.PXCI_INDEX_ID,
            IndexStatus.STALE,
            Optional.of(IndexLevel.ofRaw(1000000L)),
            Optional.of(Divisor.ofRaw(1000000L)),
            Optional.of(1000000L),
            Collections.singletonList(constituent),
            IndexHashV1.recomputeConstituentSetHash(Collections.singletonList(constituent)),
            1L,
            3L,
            sha('d'),
            sha('a'),
            policy().policyHash(),
            0);
    IndexEventV1 event =
        new IndexEventV1(
            sha('1'),
            "key",
            IndexPolicyV1.PXCI_INDEX_ID,
            Optional.<IndexReadModelV1>empty(),
            frozen,
            2L,
            4L,
            IndexReasonCodeV1.STALE_EVIDENCE,
            policy().policyHash());

    assertEquals(frozen, event.afterState());
    assertEquals(2L, event.gameDay());
    assertTrue(IndexHashVerifierV1.eventMatches(event));
  }

  private static IndexPolicyV1 policy() {
    return new IndexPolicyV1(
        1,
        1,
        IndexPolicyV1.PXCI_INDEX_ID,
        IndexLevel.ofRaw(1000000L),
        Divisor.ofRaw(1000000L),
        ObservationQuality.VALID,
        HistoryMaturity.MATURE,
        1);
  }

  private static IndexUpdateCommandV1 command(String key, long day, CommittedMarketClockV1 clock) {
    return new IndexUpdateCommandV1(
        key, IndexPolicyV1.PXCI_INDEX_ID, day, clock, policy().policyHash(), false);
  }

  private static IndexConstituentSnapshotV1 snapshot(
      long day, List<IndexConstituentInputV1> inputs) {
    return new IndexConstituentSnapshotV1(IndexPolicyV1.PXCI_INDEX_ID, day, true, sha('a'), inputs);
  }

  private static IndexConstituentInputV1 input(String company, long freeFloat) {
    return input(company, freeFloat, sha('b'), sha('c'));
  }

  private static IndexConstituentInputV1 input(String company, String instrument, long freeFloat) {
    return new IndexConstituentInputV1(
        company,
        instrument,
        true,
        true,
        false,
        true,
        Quantity.ofUnits(freeFloat),
        ObservationQuality.VALID,
        HistoryMaturity.MATURE,
        Collections.emptySet(),
        sha('b'),
        sha('c'));
  }

  private static IndexConstituentInputV1 input(
      String company, long freeFloat, String companyStateHash, String sourceHash) {
    return new IndexConstituentInputV1(
        company,
        "equity:" + company,
        true,
        true,
        false,
        true,
        Quantity.ofUnits(freeFloat),
        ObservationQuality.VALID,
        HistoryMaturity.MATURE,
        Collections.emptySet(),
        companyStateHash,
        sourceHash);
  }

  private static IndexConstituentV1 constituent(
      String company, String instrument, long freeFloat, long markRaw) {
    return new IndexConstituentV1(
        company,
        instrument,
        Quantity.ofUnits(freeFloat),
        Price.ofRaw(markRaw),
        Math.multiplyExact(freeFloat, markRaw),
        RatePpm.ofUnitInterval(1000000L),
        sha('d'),
        sha('e'));
  }

  private static IndexReadModelV1 state(
      long day, long tick, IndexConstituentV1 constituent, long cap) {
    return state(day, tick, constituent, cap, sha('a'));
  }

  private static IndexReadModelV1 state(
      long day, long tick, IndexConstituentV1 constituent, long cap, String sourceHash) {
    List<IndexConstituentV1> constituents = Collections.singletonList(constituent);
    return new IndexReadModelV1(
        IndexPolicyV1.PXCI_INDEX_ID,
        IndexStatus.ACTIVE,
        Optional.of(IndexLevel.ofRaw(cap)),
        Optional.of(Divisor.ofRaw(1000000L)),
        Optional.of(cap),
        constituents,
        IndexHashV1.recomputeConstituentSetHash(constituents),
        day,
        tick,
        sha('f'),
        sourceHash,
        policy().policyHash(),
        0);
  }

  private static IndexReadModelV1 partialState(
      List<IndexConstituentV1> constituents, String eligibleUniverseHash) {
    return new IndexReadModelV1(
        IndexPolicyV1.PXCI_INDEX_ID,
        IndexLevel.ofRaw(IndexLevel.SCALE),
        IndexStatus.DEGRADED,
        Optional.of(IndexLevel.ofRaw(1000000L)),
        Optional.of(Divisor.ofRaw(1000000L)),
        Optional.of(1000000L),
        constituents,
        IndexHashV1.recomputeConstituentSetHash(constituents),
        1L,
        3L,
        sha('d'),
        sha('e'),
        policy().policyHash(),
        0,
        2,
        1,
        RatePpm.ofUnitInterval(500000L),
        eligibleUniverseHash);
  }

  private static CommittedMarketClockV1 clock(MarkPriceQuoteV1 quote) {
    return new CommittedMarketClockV1(Collections.singletonList(quote));
  }

  private static MarkPriceQuoteV1 quote(String instrument, long tick, long markRaw) {
    return new MarkPriceQuoteV1(
        1, 1, instrument, Price.ofRaw(markRaw), tick, 1L, 1L, sha('1'), sha('2'), sha('3'));
  }

  private static String sha(char value) {
    StringBuilder builder = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      builder.append(value);
    }
    return builder.toString();
  }
}
