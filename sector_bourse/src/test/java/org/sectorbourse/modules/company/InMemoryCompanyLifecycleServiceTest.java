/*
 * 职责：独立于游戏的公司生命周期内核确定性测试，覆盖 NPC 与玩家公司的同权生命周期。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.company;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationResultV1;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationStatusV1;
import org.sectorbourse.contracts.company.CompanyLifecyclePolicyV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSettlementPort;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.company.CompanyPortableIdV1;
import org.sectorbourse.contracts.company.CompanyScanStatus;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;

/** 独立于游戏的 NPC 公司生命周期内核的确定性测试。 */
class InMemoryCompanyLifecycleServiceTest {
  @Test
  void snapshotRoundTripPreservesStatesEventsBatchesAndIdempotency() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    CompanyObservationBatchV1 batch =
        batch(
            "snapshot",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet());
    assertEquals(CompanyLifecycleMutationStatusV1.APPLIED, service.observe(batch, policy).status());

    CompanyLifecycleSnapshotV1 snapshot = service.captureSnapshot();
    InMemoryCompanyLifecycleService restored =
        InMemoryCompanyLifecycleService.restoreSnapshot(new ReentrantMutationBarrierV1(), snapshot);

    assertEquals(snapshot, restored.captureSnapshot());
    assertEquals(
        CompanyLifecycleMutationStatusV1.REPLAYED, restored.observe(batch, policy).status());
    assertEquals(
        service.byMarket("market-a").get(0).stateHash(),
        restored.byMarket("market-a").get(0).stateHash());
  }

  @Test
  void includesPlayerOwnedVisibleMarketsAndExcludesNonPublicMarkets() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecycleMutationResultV1 result =
        service.observe(
            batch(
                "excluded",
                1L,
                CompanyScanStatus.COMPLETE,
                false,
                'a',
                Arrays.asList(
                    observation(
                        "player-market",
                        "f1",
                        "industry-a",
                        CompanyMarketOwnership.PLAYER,
                        CompanyMarketVisibility.VISIBLE,
                        true,
                        200L,
                        200L),
                    observation(
                        "hidden-market",
                        "f1",
                        "industry-b",
                        CompanyMarketOwnership.NPC,
                        CompanyMarketVisibility.HIDDEN,
                        true,
                        200L,
                        200L),
                    observation(
                        "story-market",
                        "f1",
                        "industry-c",
                        CompanyMarketOwnership.NPC,
                        CompanyMarketVisibility.STORY,
                        true,
                        200L,
                        200L)),
                Collections.<String>emptySet()),
            policy("p1", 2, 2, 2, false));

    assertEquals(CompanyLifecycleMutationStatusV1.APPLIED, result.status());
    assertEquals(1, service.all().size());
    CompanyLifecycleStateV1 player = service.byMarket("player-market").get(0);
    assertEquals(Collections.singletonList("player-market"), player.coveredMarketIds());
    assertFalse(player.blockers().contains(CompanyLifecycleBlockerV1.PLAYER_OWNED_MARKET));
    assertTrue(service.byMarket("hidden-market").isEmpty());
    assertTrue(service.byMarket("story-market").isEmpty());
  }

  @Test
  void unknownIndustryIsDegradedAndRetainsEconomicProxy() {
    InMemoryCompanyLifecycleService service = service();
    CompanyMarketObservationV1 observation =
        observation(
            "indeo-market",
            "f1",
            "unknown-inductive-sector",
            CompanyMarketOwnership.NPC,
            CompanyMarketVisibility.VISIBLE,
            false,
            333L,
            444L);
    service.observe(
        batch(
            "unknown-industry",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation),
            Collections.<String>emptySet()),
        policy("p1", 2, 2, 2, false));

    CompanyLifecycleStateV1 state = service.byMarket("indeo-market").get(0);
    assertEquals(ObservationQuality.DEGRADED, state.observationQuality());
    assertTrue(state.blockers().contains(CompanyLifecycleBlockerV1.UNCLASSIFIED_INDUSTRY));
    assertEquals(333L, state.economicFlowProxy());
    assertEquals(444L, state.assetProxy());
    assertFalse(state.listed());
  }

  @Test
  void ownershipChangeEntersReviewWithoutChangingOldCompanyIdentity() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "owner-1",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "old-owner", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 before = service.byMarket("market-a").get(0);
    service.observe(
        batch(
            "owner-2",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(observation("market-a", "new-owner", "sector-a")),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 after = service.byMarket("market-a").get(0);
    assertEquals(1, service.all().size());
    assertEquals(before.identity().companyId(), after.identity().companyId());
    assertEquals(OwnershipReview.REVIEW, after.ownershipReview());
    assertTrue(after.blockers().contains(CompanyLifecycleBlockerV1.OWNERSHIP_REVIEW));
  }

  @Test
  void ownershipReviewRequiresStableWindowAndExplicitResolution() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "owner-original",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "owner-a", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "owner-changed",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(observation("market-a", "owner-b", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 firstReview = service.byMarket("market-a").get(0);
    String firstReviewHash = firstReview.stateHash();
    assertEquals(OwnershipReview.REVIEW, firstReview.ownershipReview());
    assertEquals(1, firstReview.consecutiveOwnershipStableScans());

    CompanyLifecycleMutationResultV1 premature =
        service.resolveOwnership(
            firstReview.identity().companyId(), 3L, source('c'), "resolve-premature", policy);
    assertEquals(CompanyLifecycleMutationStatusV1.REJECTED, premature.status());
    assertEquals(firstReviewHash, service.byMarket("market-a").get(0).stateHash());

    service.observe(
        batch(
            "owner-stable",
            4L,
            CompanyScanStatus.COMPLETE,
            true,
            'd',
            Collections.singletonList(observation("market-a", "owner-b", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 stableReview = service.byMarket("market-a").get(0);
    assertEquals(OwnershipReview.REVIEW, stableReview.ownershipReview());
    assertEquals(2, stableReview.consecutiveOwnershipStableScans());

    CompanyLifecycleMutationResultV1 resolved =
        service.resolveOwnership(
            stableReview.identity().companyId(), 5L, source('e'), "resolve-owner", policy);
    assertEquals(CompanyLifecycleMutationStatusV1.APPLIED, resolved.status());
    assertEquals(OwnershipReview.RESOLVED, service.byMarket("market-a").get(0).ownershipReview());

    service.observe(
        batch(
            "owner-resolved-stable",
            6L,
            CompanyScanStatus.COMPLETE,
            true,
            'f',
            Collections.singletonList(observation("market-a", "owner-b", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    assertEquals(OwnershipReview.RESOLVED, service.byMarket("market-a").get(0).ownershipReview());

    service.observe(
        batch(
            "owner-changed-again",
            7L,
            CompanyScanStatus.COMPLETE,
            true,
            'a',
            Collections.singletonList(observation("market-a", "owner-c", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    assertEquals(OwnershipReview.REVIEW, service.byMarket("market-a").get(0).ownershipReview());
  }

  @Test
  void completeObservationWindowIsRequiredBeforeListing() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    CompanyMarketObservationV1 observation = observation("market-a", "f1", "sector-a");
    service.observe(
        batch(
            "window-1",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation),
            Collections.<String>emptySet()),
        policy);
    assertFalse(service.byMarket("market-a").get(0).listed());
    service.observe(
        batch(
            "window-2",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(observation),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 listed = service.byMarket("market-a").get(0);
    assertTrue(listed.listed());
    assertEquals(HistoryMaturity.MATURE, listed.historyMaturity());
    assertTrue(listed.blockers().isEmpty());
    assertEquals(
        CompanyLifecycleReasonCodeV1.COMPANY_LISTED,
        service.events(listed.identity().companyId()).get(1).reasonCode());
  }

  @Test
  void multiMarketIncrementalObservationMergesIntoOneCompanyTransition() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "market-a-only",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleMutationResultV1 result =
        service.observe(
            batch(
                "market-a-plus-b",
                2L,
                CompanyScanStatus.COMPLETE,
                true,
                'b',
                Arrays.asList(
                    observation("market-a", "f1", "sector-a"),
                    observation("market-b", "f1", "sector-a")),
                Collections.<String>emptySet()),
            policy);

    CompanyLifecycleStateV1 state = service.byMarket("market-a").get(0);
    assertEquals(CompanyLifecycleMutationStatusV1.APPLIED, result.status());
    assertEquals(1, service.all().size());
    assertEquals(Arrays.asList("market-a", "market-b"), state.coveredMarketIds());
    assertEquals(2, state.marketObservations().size());
    assertTrue(state.missingMarketIds().isEmpty());
    assertEquals(2, service.events(state.identity().companyId()).size());
  }

  @Test
  void partialMultiMarketScanMarksOnlyAbsentMembersMissing() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "both",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Arrays.asList(
                observation("market-a", "f1", "sector-a"),
                observation("market-b", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);

    service.observe(
        batch(
            "partial-members",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 state = service.byMarket("market-b").get(0);
    assertEquals(Arrays.asList("market-a", "market-b"), state.coveredMarketIds());
    assertEquals(Collections.singleton("market-b"), state.missingMarketIds());
    assertEquals(MarketExistence.MISSING_CANDIDATE, state.marketExistence());
    assertTrue(state.blockers().contains(CompanyLifecycleBlockerV1.MARKET_MISSING));
    assertEquals(1, service.all().size());
  }

  @Test
  void completeMultiMarketScanClearsMissingMembersWithoutNewCompany() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "both",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Arrays.asList(
                observation("market-a", "f1", "sector-a"),
                observation("market-b", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "partial",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "both-again",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            Arrays.asList(
                observation("market-a", "f1", "sector-a"),
                observation("market-b", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 state = service.byMarket("market-b").get(0);
    assertEquals(1, service.all().size());
    assertTrue(state.missingMarketIds().isEmpty());
    assertEquals(MarketExistence.PRESENT, state.marketExistence());
    assertFalse(state.blockers().contains(CompanyLifecycleBlockerV1.MARKET_MISSING));
  }

  @Test
  void partialMissingScanDoesNotAccumulateListingWindow() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    List<CompanyMarketObservationV1> both =
        Arrays.asList(
            observation("market-a", "f1", "sector-a"), observation("market-b", "f1", "sector-a"));
    service.observe(
        batch(
            "complete-1",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            both,
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "partial",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "complete-2",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            both,
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 state = service.byMarket("market-a").get(0);
    assertEquals(2, state.validObservationWindows());
    assertEquals(1, state.consecutiveCompletePresentScans());
    assertFalse(state.listed());
    assertTrue(state.blockers().contains(CompanyLifecycleBlockerV1.INSUFFICIENT_COMPLETE_WINDOW));
  }

  @Test
  void partialMissingScanPreservesMergedFundamentalProxies() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    CompanyMarketObservationV1 marketA =
        observation(
            "market-a",
            "f1",
            "sector-a",
            CompanyMarketOwnership.NPC,
            CompanyMarketVisibility.VISIBLE,
            true,
            200L,
            300L);
    CompanyMarketObservationV1 marketB =
        observation(
            "market-b",
            "f1",
            "sector-a",
            CompanyMarketOwnership.NPC,
            CompanyMarketVisibility.VISIBLE,
            true,
            400L,
            500L);
    service.observe(
        batch(
            "complete",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Arrays.asList(marketA, marketB),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "partial",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(marketA),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 partial = service.byMarket("market-a").get(0);
    assertEquals(600L, partial.economicFlowProxy());
    assertEquals(800L, partial.assetProxy());

    service.observe(
        batch(
            "recovered",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            Arrays.asList(marketA, marketB),
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 recovered = service.byMarket("market-a").get(0);
    assertEquals(600L, recovered.economicFlowProxy());
    assertEquals(800L, recovered.assetProxy());
  }

  @Test
  void singleMarketCanBecomeNonPublicWithoutLosingCompanyIdentity() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "public",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);

    service.observe(
        batch(
            "player",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(
                observation(
                    "market-a",
                    "f1",
                    "sector-a",
                    CompanyMarketOwnership.PLAYER,
                    CompanyMarketVisibility.VISIBLE,
                    true,
                    200L,
                    200L)),
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 player = service.byMarket("market-a").get(0);
    assertEquals(Collections.singletonList("market-a"), player.coveredMarketIds());
    assertFalse(player.blockers().contains(CompanyLifecycleBlockerV1.PLAYER_OWNED_MARKET));

    for (CompanyMarketVisibility visibility :
        Arrays.asList(
            CompanyMarketVisibility.HIDDEN,
            CompanyMarketVisibility.TEMPORARY,
            CompanyMarketVisibility.STORY)) {
      service.observe(
          batch(
              "visibility-" + visibility.name(),
              3L + visibility.ordinal(),
              CompanyScanStatus.COMPLETE,
              true,
              'c',
              Collections.singletonList(
                  observation(
                      "market-a",
                      "f1",
                      "sector-a",
                      CompanyMarketOwnership.NPC,
                      visibility,
                      true,
                      200L,
                      200L)),
              Collections.<String>emptySet()),
          policy);
      CompanyLifecycleStateV1 state = service.byMarket("market-a").get(0);
      assertEquals(Collections.singletonList("market-a"), state.coveredMarketIds());
      assertTrue(state.blockers().contains(CompanyLifecycleBlockerV1.NON_PUBLIC_MARKET));
    }
  }

  @Test
  void multiMarketCanBecomePlayerAndHiddenWithoutErasingMembers() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "public",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Arrays.asList(
                observation("market-a", "f1", "sector-a"),
                observation("market-b", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "mixed-non-public",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Arrays.asList(
                observation(
                    "market-a",
                    "f1",
                    "sector-a",
                    CompanyMarketOwnership.PLAYER,
                    CompanyMarketVisibility.VISIBLE,
                    true,
                    200L,
                    200L),
                observation(
                    "market-b",
                    "f1",
                    "sector-a",
                    CompanyMarketOwnership.NPC,
                    CompanyMarketVisibility.HIDDEN,
                    true,
                    200L,
                    200L)),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 state = service.byMarket("market-a").get(0);
    assertEquals(Arrays.asList("market-a", "market-b"), state.coveredMarketIds());
    assertFalse(state.blockers().contains(CompanyLifecycleBlockerV1.PLAYER_OWNED_MARKET));
    assertTrue(state.blockers().contains(CompanyLifecycleBlockerV1.NON_PUBLIC_MARKET));
  }

  @Test
  void partialAndAbortedScansDoNotAdvanceMissingOrDelist() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "present",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    String before = service.byMarket("market-a").get(0).stateHash();
    service.observe(
        batch(
            "partial",
            2L,
            CompanyScanStatus.PARTIAL,
            true,
            'b',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.singleton("market-a")),
        policy);
    service.observe(
        batch(
            "aborted",
            3L,
            CompanyScanStatus.ABORTED,
            true,
            'c',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.singleton("market-a")),
        policy);

    assertEquals(before, service.byMarket("market-a").get(0).stateHash());
    assertEquals(0, service.byMarket("market-a").get(0).consecutiveCompleteMissingScans());
  }

  @Test
  void adapterDisabledAndEnvironmentSwitchDoNotCountMissing() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "present",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    String before = service.byMarket("market-a").get(0).stateHash();
    service.observe(
        batch(
            "adapter-disabled",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            false,
            1L,
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.singleton("market-a")),
        policy);
    assertEquals(before, service.byMarket("market-a").get(0).stateHash());
    service.observe(
        batch(
            "environment-switch",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            true,
            2L,
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.singleton("market-a")),
        policy);
    CompanyLifecycleStateV1 reset = service.byMarket("market-a").get(0);
    assertNotEquals(before, reset.stateHash());
    assertEquals(0, reset.consecutiveCompleteMissingScans());
    assertEquals(HistoryMaturity.COLD_START, reset.historyMaturity());
  }

  @Test
  void environmentSwitchResetsMissingContinuityWindow() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 3, 2, false);
    service.observe(
        batch(
            "present",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "missing-before-switch",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.<String>emptySet()),
        policy);
    assertEquals(1, service.byMarket("market-a").get(0).consecutiveCompleteMissingScans());

    service.observe(
        batch(
            "environment-switch",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            true,
            2L,
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 reset = service.byMarket("market-a").get(0);
    assertEquals(0, reset.consecutiveCompleteMissingScans());
    assertEquals(MarketExistence.MISSING_CANDIDATE, reset.marketExistence());
  }

  @Test
  void environmentSwitchResetsRebirthContinuityWindow() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 1, 3, false);
    CompanyMarketObservationV1 present = observation("market-a", "f1", "sector-a");
    service.observe(
        batch(
            "present",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(present),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "tombstone",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.singleton("market-a")),
        policy);
    service.observe(
        batch(
            "rebirth-one",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            Collections.singletonList(present),
            Collections.<String>emptySet()),
        policy);
    assertEquals(1, service.byMarket("market-a").get(0).consecutiveRebirthScans());

    service.observe(
        batch(
            "environment-switch",
            4L,
            CompanyScanStatus.COMPLETE,
            true,
            'd',
            true,
            2L,
            Collections.singletonList(present),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 reset = service.byMarket("market-a").get(0);
    assertEquals(0, reset.consecutiveRebirthScans());
    assertEquals(MarketExistence.REBIRTH_CANDIDATE, reset.marketExistence());
    assertEquals(0L, reset.identity().generation());
  }

  @Test
  void environmentSwitchResetsOwnershipContinuityWindow() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "owner-a",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "owner-a", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "owner-b",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(observation("market-a", "owner-b", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    assertEquals(1, service.byMarket("market-a").get(0).consecutiveOwnershipStableScans());

    service.observe(
        batch(
            "environment-switch",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            true,
            2L,
            Collections.singletonList(observation("market-a", "owner-b", "sector-a")),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 reset = service.byMarket("market-a").get(0);
    assertEquals(0, reset.consecutiveOwnershipStableScans());
    assertEquals(OwnershipReview.REVIEW, reset.ownershipReview());
  }

  @Test
  void environmentSwitchWithOwnershipChangeStillEntersReview() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "owner-a",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "owner-a", "sector-a")),
            Collections.<String>emptySet()),
        policy);

    service.observe(
        batch(
            "environment-owner-b",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            true,
            2L,
            Collections.singletonList(observation("market-a", "owner-b", "sector-a")),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 changed = service.byMarket("market-a").get(0);
    assertEquals(OwnershipReview.REVIEW, changed.ownershipReview());
    assertEquals(1, changed.consecutiveOwnershipStableScans());
    assertTrue(changed.blockers().contains(CompanyLifecycleBlockerV1.OWNERSHIP_REVIEW));
  }

  @Test
  void missingScanInterruptsOwnershipStableWindow() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "owner-a",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "owner-a", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "owner-b",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(observation("market-a", "owner-b", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    assertEquals(1, service.byMarket("market-a").get(0).consecutiveOwnershipStableScans());
    service.observe(
        batch(
            "missing",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.<String>emptySet()),
        policy);
    assertEquals(0, service.byMarket("market-a").get(0).consecutiveOwnershipStableScans());
    service.observe(
        batch(
            "owner-b-again",
            4L,
            CompanyScanStatus.COMPLETE,
            true,
            'd',
            Collections.singletonList(observation("market-a", "owner-b", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 review = service.byMarket("market-a").get(0);
    assertEquals(1, review.consecutiveOwnershipStableScans());
    CompanyLifecycleMutationResultV1 result =
        service.resolveOwnership(
            review.identity().companyId(), 5L, source('e'), "resolve-too-early", policy);
    assertEquals(CompanyLifecycleMutationStatusV1.REJECTED, result.status());
    assertEquals(OwnershipReview.REVIEW, service.byMarket("market-a").get(0).ownershipReview());
  }

  @Test
  void tombstoneRequiresConsecutiveCompleteMissingScansAndDeletionEvidence() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "present",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "missing-1",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "missing-2",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 candidate = service.byMarket("market-a").get(0);
    assertEquals(MarketExistence.MISSING_CANDIDATE, candidate.marketExistence());
    assertNotEquals(InstrumentLifecycle.DELIST_PENDING, candidate.instrumentLifecycle());

    service.observe(
        batch(
            "missing-3-with-evidence",
            4L,
            CompanyScanStatus.COMPLETE,
            true,
            'd',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.singleton("market-a")),
        policy);
    CompanyLifecycleStateV1 tombstone = service.byMarket("market-a").get(0);
    assertEquals(MarketExistence.TOMBSTONE_CONFIRMED, tombstone.marketExistence());
    assertEquals(InstrumentLifecycle.DELIST_PENDING, tombstone.instrumentLifecycle());
  }

  @Test
  void settledInstrumentDoesNotReviveWhenMarketReappears() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "present",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 before = service.byMarket("market-a").get(0);
    assertEquals(
        CompanyLifecycleMutationStatusV1.APPLIED,
        service
            .markSettled(before.identity().companyId(), 2L, source('f'), "settle-1", policy)
            .status());
    CompanyLifecycleStateV1 settled = service.byMarket("market-a").get(0);
    assertEquals(InstrumentLifecycle.SETTLED, settled.instrumentLifecycle());
    service.observe(
        batch(
            "settled-reappears",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'f',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);

    assertEquals(settled.stateHash(), service.byMarket("market-a").get(0).stateHash());
    assertEquals(
        InstrumentLifecycle.SETTLED, service.byMarket("market-a").get(0).instrumentLifecycle());
  }

  @Test
  void stagedTerminationPublishesRollsBackAndReplaysExactLifecycleCandidate() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "present",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "missing-1",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "missing-2",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "missing-3",
            4L,
            CompanyScanStatus.COMPLETE,
            true,
            'd',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.singleton("market-a")),
        policy);
    CompanyLifecycleStateV1 pending = service.byMarket("market-a").get(0);
    assertEquals(InstrumentLifecycle.DELIST_PENDING, pending.instrumentLifecycle());
    String evidenceHash = source('e');

    CompanyLifecycleSettlementPort.CompanySettlementCandidate candidate =
        service.prepareSettled(
            pending.identity().companyId(), pending.stateHash(), "settle-1", evidenceHash, 5L);
    assertEquals(
        InstrumentLifecycle.DELIST_PENDING,
        service.byMarket("market-a").get(0).instrumentLifecycle());

    service.publishPrepared(candidate);
    CompanyLifecycleStateV1 settled = service.byMarket("market-a").get(0);
    assertEquals(InstrumentLifecycle.SETTLED, settled.instrumentLifecycle());

    service.rollbackPrepared(candidate);
    assertEquals(pending.stateHash(), service.byMarket("market-a").get(0).stateHash());

    service.publishPrepared(candidate);
    assertEquals(settled.stateHash(), service.byMarket("market-a").get(0).stateHash());

    CompanyLifecycleSettlementPort.CompanySettlementCandidate replay =
        service.prepareSettled(
            pending.identity().companyId(), pending.stateHash(), "settle-1", evidenceHash, 5L);
    service.publishPrepared(replay);
    assertEquals(settled.stateHash(), service.byMarket("market-a").get(0).stateHash());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            service.prepareSettled(
                pending.identity().companyId(),
                pending.stateHash(),
                "settle-conflict",
                evidenceHash,
                5L));
  }

  @Test
  void rebirthRequiresWindowAndAdvancesGeneration() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 1, 2, false);
    CompanyMarketObservationV1 present = observation("market-a", "f1", "sector-a");
    service.observe(
        batch(
            "present",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(present),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "tombstone",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.singleton("market-a")),
        policy);
    service.observe(
        batch(
            "rebirth-1",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            Collections.singletonList(present),
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 candidate = service.byMarket("market-a").get(0);
    assertEquals(MarketExistence.REBIRTH_CANDIDATE, candidate.marketExistence());
    assertEquals(0L, candidate.identity().generation());
    service.observe(
        batch(
            "rebirth-2",
            4L,
            CompanyScanStatus.COMPLETE,
            true,
            'd',
            Collections.singletonList(present),
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 reborn = service.byMarket("market-a").get(0);
    assertEquals(MarketExistence.PRESENT, reborn.marketExistence());
    assertEquals(1L, reborn.identity().generation());
  }

  @Test
  void rebirthRejectsInstanceFingerprintAndGenerationMismatch() {
    assertRebirthIdentityMismatch(
        observationWithIdentity("market-a", "instance-new", 'a', 1L, "f1", "sector-a", 1000000L));
    assertRebirthIdentityMismatch(
        observationWithIdentity(
            "market-a", "instance-market-a", 'b', 1L, "f1", "sector-a", 1000000L));
    assertRebirthIdentityMismatch(
        observationWithIdentity(
            "market-a", "instance-market-a", 'a', 2L, "f1", "sector-a", 1000000L));
  }

  @Test
  void listedIsClearedByOwnershipReview() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    CompanyMarketObservationV1 original = observation("market-a", "owner-a", "sector-a");
    service.observe(
        batch(
            "listed-1",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(original),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "listed-2",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(original),
            Collections.<String>emptySet()),
        policy);
    assertTrue(service.byMarket("market-a").get(0).listed());

    service.observe(
        batch(
            "owner-review",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            Collections.singletonList(observation("market-a", "owner-b", "sector-a")),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 state = service.byMarket("market-a").get(0);
    assertFalse(state.listed());
    assertTrue(state.blockers().contains(CompanyLifecycleBlockerV1.OWNERSHIP_REVIEW));
  }

  @Test
  void listedIsClearedByInvalidQuality() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "valid-baseline-1",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "valid-baseline-2",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    assertTrue(service.byMarket("market-a").get(0).listed());
    service.observe(
        batch(
            "invalid-quality",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            Collections.singletonList(
                observationWithFlags(
                    "market-a",
                    CompanyMarketOwnership.NPC,
                    CompanyMarketVisibility.VISIBLE,
                    true,
                    false,
                    true,
                    1000000L)),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 state = service.byMarket("market-a").get(0);
    assertFalse(state.listed());
    assertEquals(ObservationQuality.INVALID, state.observationQuality());
    assertTrue(state.blockers().contains(CompanyLifecycleBlockerV1.QUALITY_NOT_VALID));
  }

  @Test
  void listedIsClearedWhenHistoryIsNotMature() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 3, 2, 2, false);
    service.observe(
        batch(
            "cold-start",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 state = service.byMarket("market-a").get(0);
    assertFalse(state.listed());
    assertTrue(state.blockers().contains(CompanyLifecycleBlockerV1.HISTORY_NOT_MATURE));
  }

  @Test
  void listedIsClearedByInsufficientCoverage() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    CompanyMarketObservationV1 lowCoverage =
        observationWithFlags(
            "market-a",
            CompanyMarketOwnership.NPC,
            CompanyMarketVisibility.VISIBLE,
            true,
            true,
            true,
            500000L);
    service.observe(
        batch(
            "coverage-1",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(lowCoverage),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "coverage-2",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(lowCoverage),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 state = service.byMarket("market-a").get(0);
    assertFalse(state.listed());
    assertTrue(state.blockers().contains(CompanyLifecycleBlockerV1.INSUFFICIENT_SECTOR_COVERAGE));
  }

  @Test
  void staleQualityUsesBatchDayAndClearsListingAfterWindow() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 1, 2, 2, false, 2);
    CompanyMarketObservationV1 observation = observation("market-a", "f1", "sector-a");
    service.observe(
        batch(
            "day-1",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "day-2-missing",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "day-3-boundary",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            Collections.singletonList(observation),
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 boundary = service.byMarket("market-a").get(0);
    assertEquals(ObservationQuality.VALID, boundary.observationQuality());
    assertTrue(boundary.listed());

    service.observe(
        batch(
            "day-4-missing",
            4L,
            CompanyScanStatus.COMPLETE,
            true,
            'd',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "day-6-stale",
            6L,
            CompanyScanStatus.COMPLETE,
            true,
            'e',
            Collections.singletonList(observation),
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 stale = service.byMarket("market-a").get(0);
    assertEquals(ObservationQuality.STALE, stale.observationQuality());
    assertFalse(stale.listed());
    assertTrue(stale.blockers().contains(CompanyLifecycleBlockerV1.QUALITY_NOT_VALID));
  }

  @Test
  void missingLastValidTimestampMakesNextPresentObservationStale() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false, 10);
    service.observe(
        batch(
            "invalid-baseline",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(
                observationWithFlags(
                    "market-a",
                    CompanyMarketOwnership.NPC,
                    CompanyMarketVisibility.VISIBLE,
                    true,
                    false,
                    true,
                    1000000L)),
            Collections.<String>emptySet()),
        policy);
    assertEquals(1, service.all().size());
    assertEquals(-1L, service.byMarket("market-a").get(0).lastValidObservationGameDay());
    assertEquals(
        ObservationQuality.INVALID, service.byMarket("market-a").get(0).observationQuality());
    service.observe(
        batch(
            "readable-without-valid-baseline",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 state = service.byMarket("market-a").get(0);
    assertEquals(-1L, state.lastValidObservationGameDay());
    assertEquals(ObservationQuality.STALE, state.observationQuality());
    assertFalse(state.listed());
  }

  @Test
  void missingTransitionPreservesNonPublicAndUnclassifiedBlockers() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "public-baseline",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Arrays.asList(
                observation("market-a", "f1", "sector-a"),
                observation("market-b", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    List<CompanyMarketObservationV1> nonPublic =
        Arrays.asList(
            observation(
                "market-a",
                "f1",
                "sector-a",
                CompanyMarketOwnership.NPC,
                CompanyMarketVisibility.HIDDEN,
                true,
                200L,
                200L),
            observation(
                "market-b",
                "f1",
                "unknown-sector",
                CompanyMarketOwnership.PLAYER,
                CompanyMarketVisibility.VISIBLE,
                false,
                200L,
                200L));
    service.observe(
        batch(
            "non-public",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            nonPublic,
            Collections.<String>emptySet()),
        policy);

    service.observe(
        batch(
            "missing",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 missing = service.byMarket("market-a").get(0);
    assertTrue(missing.blockers().contains(CompanyLifecycleBlockerV1.NON_PUBLIC_MARKET));
    assertFalse(missing.blockers().contains(CompanyLifecycleBlockerV1.PLAYER_OWNED_MARKET));
    assertTrue(missing.blockers().contains(CompanyLifecycleBlockerV1.UNCLASSIFIED_INDUSTRY));
    assertTrue(missing.blockers().contains(CompanyLifecycleBlockerV1.MARKET_MISSING));

    service.observe(
        batch(
            "recovered",
            4L,
            CompanyScanStatus.COMPLETE,
            true,
            'd',
            nonPublic,
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 recovered = service.byMarket("market-a").get(0);
    assertTrue(recovered.blockers().contains(CompanyLifecycleBlockerV1.NON_PUBLIC_MARKET));
    assertFalse(recovered.blockers().contains(CompanyLifecycleBlockerV1.PLAYER_OWNED_MARKET));
    assertTrue(recovered.blockers().contains(CompanyLifecycleBlockerV1.UNCLASSIFIED_INDUSTRY));
    assertTrue(recovered.missingMarketIds().isEmpty());
  }

  @Test
  void duplicateAndConflictingBatchesAreIdempotentAndDoNotMutateState() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    CompanyObservationBatchV1 batch =
        batch(
            "same-key",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet());
    assertEquals(CompanyLifecycleMutationStatusV1.APPLIED, service.observe(batch, policy).status());
    String stateHash = service.all().get(0).stateHash();
    assertEquals(
        CompanyLifecycleMutationStatusV1.REPLAYED, service.observe(batch, policy).status());
    CompanyObservationBatchV1 conflict =
        batch(
            "same-key",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'b',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet());
    assertEquals(
        CompanyLifecycleMutationStatusV1.CONFLICT, service.observe(conflict, policy).status());
    assertEquals(stateHash, service.all().get(0).stateHash());
  }

  @Test
  void rejectedAggregationOverflowPublishesNothing() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    List<CompanyMarketObservationV1> observations =
        Arrays.asList(
            observation("market-a", "f1", "sector-a", Long.MAX_VALUE),
            observation("market-b", "f1", "sector-a", Long.MAX_VALUE));

    CompanyLifecycleMutationResultV1 result =
        service.observe(
            batch(
                "overflow",
                1L,
                CompanyScanStatus.COMPLETE,
                false,
                'a',
                observations,
                Collections.<String>emptySet()),
            policy);

    assertEquals(CompanyLifecycleMutationStatusV1.REJECTED, result.status());
    assertTrue(service.all().isEmpty());
  }

  @Test
  void policyVersionChangeIsCarriedByStateAndEventEvidence() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 firstPolicy = policy("p1", 2, 2, 2, false);
    CompanyLifecyclePolicyV1 secondPolicy = policy("p2", 2, 2, 2, false);
    CompanyMarketObservationV1 observation = observation("market-a", "f1", "sector-a");
    service.observe(
        batch(
            "policy-1",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation),
            Collections.<String>emptySet()),
        firstPolicy);
    String firstHash = service.byMarket("market-a").get(0).policyHash();
    service.observe(
        batch(
            "policy-2",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(observation),
            Collections.<String>emptySet()),
        secondPolicy);

    CompanyLifecycleStateV1 state = service.byMarket("market-a").get(0);
    assertNotEquals(firstHash, state.policyHash());
    assertTrue(
        service.events(state.identity().companyId()).stream()
            .anyMatch(event -> event.policyHash().equals(state.policyHash())));
  }

  @Test
  void concurrentIdenticalObservationsCommitOnce() throws Exception {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    CompanyObservationBatchV1 batch =
        batch(
            "concurrent",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet());
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      Future<CompanyLifecycleMutationStatusV1> first =
          executor.submit(
              () -> {
                start.await();
                return service.observe(batch, policy).status();
              });
      Future<CompanyLifecycleMutationStatusV1> second =
          executor.submit(
              () -> {
                start.await();
                return service.observe(batch, policy).status();
              });
      start.countDown();
      Set<CompanyLifecycleMutationStatusV1> statuses =
          new HashSet<CompanyLifecycleMutationStatusV1>(
              Arrays.asList(first.get(5L, TimeUnit.SECONDS), second.get(5L, TimeUnit.SECONDS)));
      assertEquals(
          new HashSet<CompanyLifecycleMutationStatusV1>(
              Arrays.asList(
                  CompanyLifecycleMutationStatusV1.APPLIED,
                  CompanyLifecycleMutationStatusV1.REPLAYED)),
          statuses);
      assertEquals(1, service.all().size());
      assertEquals(1, service.events(service.all().get(0).identity().companyId()).size());
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void hundredCompanyReplayIsDeterministicAndQueryable() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    List<CompanyMarketObservationV1> observations = new ArrayList<CompanyMarketObservationV1>();
    for (int index = 0; index < 100; index++) {
      observations.add(observation("market-" + index, "faction-" + index, "sector-" + index));
    }
    CompanyObservationBatchV1 batch =
        batch(
            "hundred",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            observations,
            Collections.<String>emptySet());
    service.observe(batch, policy);
    List<String> hashes = new ArrayList<String>();
    for (CompanyLifecycleStateV1 state : service.all()) {
      hashes.add(state.stateHash());
    }
    assertEquals(100, hashes.size());
    assertEquals(
        CompanyLifecycleMutationStatusV1.REPLAYED, service.observe(batch, policy).status());
    List<String> replayHashes = new ArrayList<String>();
    for (CompanyLifecycleStateV1 state : service.all()) {
      replayHashes.add(state.stateHash());
    }
    assertEquals(hashes, replayHashes);
    assertEquals(1, service.byFaction("faction-42").size());
    assertEquals(1, service.bySector("sector-42").size());
    assertEquals(1, service.byMarket("market-42").size());
  }

  @Test
  void qualityOwnershipAndSettlementBlockersRemainOrthogonal() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 2, 2, false);
    service.observe(
        batch(
            "base",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "owner-a", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    service.observe(
        batch(
            "owner-change",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(observation("market-a", "owner-b", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 review = service.byMarket("market-a").get(0);
    assertTrue(review.blockers().contains(CompanyLifecycleBlockerV1.OWNERSHIP_REVIEW));
    service.observe(
        batch(
            "owner-stable",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            Collections.singletonList(observation("market-a", "owner-b", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    service.resolveOwnership(
        review.identity().companyId(), 4L, source('d'), "resolve-owner", policy);
    CompanyLifecycleStateV1 resolved = service.byMarket("market-a").get(0);
    assertFalse(resolved.blockers().contains(CompanyLifecycleBlockerV1.OWNERSHIP_REVIEW));
    service.markSettled(resolved.identity().companyId(), 5L, source('e'), "settle", policy);
    service.observe(
        batch(
            "after-settle",
            6L,
            CompanyScanStatus.COMPLETE,
            true,
            'f',
            Collections.singletonList(observation("market-a", "owner-b", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 settled = service.byMarket("market-a").get(0);
    assertEquals(InstrumentLifecycle.SETTLED, settled.instrumentLifecycle());
    assertTrue(settled.blockers().contains(CompanyLifecycleBlockerV1.SETTLED));
  }

  @Test
  void independentMarketSplitUsesVersionedPolicyThresholds() {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p-split", 2, 2, 2, true);
    service.observe(
        batch(
            "split",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "faction-a", "sector-a")),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 state = service.byMarket("market-a").get(0);
    assertEquals(
        CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY, state.identity().aggregationKind());
  }

  @Test
  void catalogLifecycleCreatesPortableIdentityAndMatchesLegacyObservationCaseInsensitively() {
    String profile = "company.faction-a.frontier_group";
    CompanyCatalogEntryV1 entry =
        new CompanyCatalogEntryV1(
            CompanyPortableIdV1.derive("vanilla", "faction-a", "frontier", profile),
            profile,
            "vanilla",
            "faction-a",
            "frontier",
            "测试前沿",
            "Test Frontier",
            "FRT",
            "MANUAL",
            "PUBLIC");
    CompanyCatalogV1 catalog = CompanyCatalogV1.of(Collections.singletonList(entry));
    InMemoryCompanyLifecycleService service =
        new InMemoryCompanyLifecycleService(new ReentrantMutationBarrierV1(), catalog);
    CompanyLifecyclePolicyV1 policy = policy("p-catalog", 1, 1, 1, false);

    service.observe(
        batch(
            "catalog-first",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "faction-a", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    CompanyLifecycleStateV1 first = service.byMarket("market-a").get(0);
    assertEquals(
        CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY, first.identity().aggregationKind());
    assertEquals(entry.companyId(), first.identity().companyId());

    service.observe(
        batch(
            "catalog-second",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(observation("market-a", "FACTION-A", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    assertEquals(1, service.all().size());
    assertEquals(1, service.byMarket("market-a").size());
    assertEquals(entry.companyId(), service.byMarket("market-a").get(0).identity().companyId());

    InMemoryCompanyLifecycleService restored =
        InMemoryCompanyLifecycleService.restoreSnapshot(
            new ReentrantMutationBarrierV1(), service.captureSnapshot(), catalog);
    assertTrue(
        restored.byMarket("market-a").get(0).identity().companyId().equals(entry.companyId()));

    InMemoryCompanyLifecycleService legacy = service();
    legacy.observe(
        batch(
            "legacy-first",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "faction-a", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    InMemoryCompanyLifecycleService restoredLegacy =
        InMemoryCompanyLifecycleService.restoreSnapshot(
            new ReentrantMutationBarrierV1(), legacy.captureSnapshot(), catalog);
    restoredLegacy.observe(
        batch(
            "legacy-second",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.singletonList(observation("market-b", "faction-a", "sector-b")),
            Collections.<String>emptySet()),
        policy);
    assertEquals(2, restoredLegacy.all().size());
    assertTrue(
        restoredLegacy.all().stream()
            .allMatch(
                state ->
                    state.identity().aggregationKind()
                        == CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM));
  }

  private static InMemoryCompanyLifecycleService service() {
    return new InMemoryCompanyLifecycleService(new ReentrantMutationBarrierV1());
  }

  private static CompanyLifecyclePolicyV1 policy(
      String version,
      int listingScans,
      int tombstoneScans,
      int rebirthScans,
      boolean splitEnabled) {
    return policy(version, listingScans, tombstoneScans, rebirthScans, splitEnabled, 10);
  }

  private static CompanyLifecyclePolicyV1 policy(
      String version,
      int listingScans,
      int tombstoneScans,
      int rebirthScans,
      boolean splitEnabled,
      int staleAfterGameDays) {
    return new CompanyLifecyclePolicyV1(
        1,
        1,
        version,
        listingScans,
        100L,
        100L,
        RatePpm.ofUnitInterval(900000L),
        splitEnabled,
        1,
        RatePpm.ofUnitInterval(900000L),
        100L,
        100L,
        tombstoneScans,
        2,
        rebirthScans,
        1,
        2,
        staleAfterGameDays,
        RatePpm.ofUnitInterval(500000L),
        RatePpm.ofUnitInterval(400000L),
        2);
  }

  private static void assertRebirthIdentityMismatch(CompanyMarketObservationV1 changedObservation) {
    InMemoryCompanyLifecycleService service = service();
    CompanyLifecyclePolicyV1 policy = policy("p1", 2, 1, 2, false);
    service.observe(
        batch(
            "old-identity",
            1L,
            CompanyScanStatus.COMPLETE,
            false,
            'a',
            Collections.singletonList(observation("market-a", "f1", "sector-a")),
            Collections.<String>emptySet()),
        policy);
    String oldFingerprint = service.byMarket("market-a").get(0).marketFingerprintSetHash();
    service.observe(
        batch(
            "tombstone",
            2L,
            CompanyScanStatus.COMPLETE,
            true,
            'b',
            Collections.<CompanyMarketObservationV1>emptyList(),
            Collections.singleton("market-a")),
        policy);
    service.observe(
        batch(
            "mismatched-rebirth",
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            'c',
            Collections.singletonList(changedObservation),
            Collections.<String>emptySet()),
        policy);

    CompanyLifecycleStateV1 replaced = service.byMarket("market-a").get(0);
    assertEquals(MarketExistence.REPLACED, replaced.marketExistence());
    assertEquals(InstrumentLifecycle.DELIST_PENDING, replaced.instrumentLifecycle());
    assertEquals(0L, replaced.identity().generation());
    assertEquals(oldFingerprint, replaced.marketFingerprintSetHash());

    service.observe(
        batch(
            "mismatched-rebirth-again",
            4L,
            CompanyScanStatus.COMPLETE,
            true,
            'd',
            Collections.singletonList(changedObservation),
            Collections.<String>emptySet()),
        policy);
    assertEquals(0L, service.byMarket("market-a").get(0).identity().generation());
  }

  private static CompanyMarketObservationV1 observation(
      String marketId, String factionId, String sector) {
    return observation(
        marketId,
        factionId,
        sector,
        CompanyMarketOwnership.NPC,
        CompanyMarketVisibility.VISIBLE,
        true,
        200L,
        200L);
  }

  private static CompanyMarketObservationV1 observation(
      String marketId, String factionId, String sector, long assetProxy) {
    return observation(
        marketId,
        factionId,
        sector,
        CompanyMarketOwnership.NPC,
        CompanyMarketVisibility.VISIBLE,
        true,
        200L,
        assetProxy);
  }

  private static CompanyMarketObservationV1 observation(
      String marketId,
      String factionId,
      String sector,
      CompanyMarketOwnership ownership,
      CompanyMarketVisibility visibility,
      boolean sectorClassified,
      long economicFlow,
      long assetProxy) {
    return observationWithIdentity(
        marketId,
        "instance-" + marketId,
        'a',
        1L,
        factionId,
        sector,
        1000000L,
        ownership,
        visibility,
        sectorClassified,
        economicFlow,
        assetProxy,
        true,
        true,
        false);
  }

  private static CompanyMarketObservationV1 observationWithIdentity(
      String marketId,
      String marketInstanceId,
      char fingerprintCharacter,
      long marketGeneration,
      String factionId,
      String sector,
      long coveragePpm) {
    return observationWithIdentity(
        marketId,
        marketInstanceId,
        fingerprintCharacter,
        marketGeneration,
        factionId,
        sector,
        coveragePpm,
        CompanyMarketOwnership.NPC,
        CompanyMarketVisibility.VISIBLE,
        true,
        200L,
        200L,
        true,
        true,
        false);
  }

  private static CompanyMarketObservationV1 observationWithFlags(
      String marketId,
      CompanyMarketOwnership ownership,
      CompanyMarketVisibility visibility,
      boolean sectorClassified,
      boolean readable,
      boolean activeEconomy,
      long coveragePpm) {
    return observationWithIdentity(
        marketId,
        "instance-" + marketId,
        'a',
        1L,
        "f1",
        "sector-a",
        coveragePpm,
        ownership,
        visibility,
        sectorClassified,
        200L,
        200L,
        readable,
        activeEconomy,
        false);
  }

  private static CompanyMarketObservationV1 observationWithIdentity(
      String marketId,
      String marketInstanceId,
      char fingerprintCharacter,
      long marketGeneration,
      String factionId,
      String sector,
      long coveragePpm,
      CompanyMarketOwnership ownership,
      CompanyMarketVisibility visibility,
      boolean sectorClassified,
      long economicFlow,
      long assetProxy,
      boolean readable,
      boolean activeEconomy,
      boolean replacementEvidence) {
    return new CompanyMarketObservationV1(
        marketId,
        marketInstanceId,
        repeat(fingerprintCharacter),
        ownership == CompanyMarketOwnership.UNKNOWN
            ? Optional.<String>empty()
            : Optional.of(factionId),
        ownership,
        visibility,
        sector,
        sectorClassified,
        RatePpm.ofUnitInterval(coveragePpm),
        economicFlow,
        assetProxy,
        readable,
        activeEconomy,
        marketGeneration,
        replacementEvidence);
  }

  private static CompanyObservationBatchV1 batch(
      String key,
      long day,
      CompanyScanStatus status,
      boolean baselineReady,
      char sourceCharacter,
      List<CompanyMarketObservationV1> observations,
      Set<String> deletionEvidence) {
    return batch(
        key, day, status, baselineReady, sourceCharacter, true, 1L, observations, deletionEvidence);
  }

  private static CompanyObservationBatchV1 batch(
      String key,
      long day,
      CompanyScanStatus status,
      boolean baselineReady,
      char sourceCharacter,
      boolean adapterEnabled,
      long environmentGeneration,
      List<CompanyMarketObservationV1> observations,
      Set<String> deletionEvidence) {
    return new CompanyObservationBatchV1(
        key,
        key,
        day,
        day,
        status,
        adapterEnabled,
        baselineReady,
        environmentGeneration,
        source(sourceCharacter),
        observations,
        new TreeSet<String>(deletionEvidence));
  }

  private static String source(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }

  private static String repeat(char value) {
    return source(value);
  }
}
