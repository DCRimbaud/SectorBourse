// 公司契约的类型化规范哈希编码器，包私有，供身份与生命周期记录派生稳定哈希。
// 每个哈希以域分隔前缀开头，字段按固定顺序写入，集合先定序再编码，保证跨进程可复现。
// 公司 ID、策略哈希、批次哈希、状态哈希、事件哈希与快照哈希均由此派生，任何字段顺序或编码变更都会破坏持久化兼容性。
// 输入必须已通过文本校验；本类不校验语义，只保证相同输入产生相同的小写十六进制 SHA-256。
// 线程安全：每次调用创建独立摘要实例，无共享可变状态。

package org.sectorbourse.contracts.company;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** 包私有的类型化规范哈希编码器，用于公司契约。 */
final class CompanyCanonicalHash {
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private CompanyCanonicalHash() {}

  static String companyId(
      CompanyAggregationKindV1 kind,
      String factionId,
      String normalizedSector,
      Optional<String> independentMarketId) {
    MessageDigest digest = digest();
    update(digest, "NPC_COMPANY_ID_V1");
    update(digest, kind.name());
    update(digest, factionId);
    update(digest, normalizedSector);
    updateOptional(digest, independentMarketId);
    return finish(digest);
  }

  static String policyHash(CompanyLifecyclePolicyV1 policy) {
    MessageDigest digest = digest();
    update(digest, "COMPANY_LIFECYCLE_POLICY_V1");
    update(digest, Integer.toString(policy.schemaVersion()));
    update(digest, Integer.toString(policy.canonicalEncodingVersion()));
    update(digest, policy.policyVersion());
    update(digest, Integer.toString(policy.companyListingMinCompleteScans()));
    update(digest, Long.toString(policy.companyListingMinEconomicFlowProxy()));
    update(digest, Long.toString(policy.companyListingMinAssetProxy()));
    update(digest, Long.toString(policy.companyListingMinSectorCoverage().ppm()));
    update(digest, Boolean.toString(policy.independentMarketSplitEnabled()));
    update(digest, Integer.toString(policy.independentMarketSplitMinMarketCount()));
    update(digest, Long.toString(policy.independentMarketSplitMinCoverage().ppm()));
    update(digest, Long.toString(policy.independentMarketSplitMinEconomicFlowProxy()));
    update(digest, Long.toString(policy.independentMarketSplitMinAssetProxy()));
    update(digest, Integer.toString(policy.tombstoneConsecutiveCompleteMissingScans()));
    update(digest, Integer.toString(policy.ownershipResolutionStableScans()));
    update(digest, Integer.toString(policy.rebirthConsecutiveCompleteScans()));
    update(digest, Integer.toString(policy.partialHistoryMinValidScans()));
    update(digest, Integer.toString(policy.matureHistoryMinValidScans()));
    update(digest, Integer.toString(policy.staleAfterGameDays()));
    update(digest, Long.toString(policy.suspensionCoverageThreshold().ppm()));
    update(digest, Long.toString(policy.delistReviewCoverageThreshold().ppm()));
    update(digest, Integer.toString(policy.delistReviewConsecutiveCompleteScans()));
    return finish(digest);
  }

  static String observationBatchHash(CompanyObservationBatchV1 batch) {
    MessageDigest digest = digest();
    update(digest, "COMPANY_OBSERVATION_BATCH_V1");
    update(digest, batch.scanId());
    update(digest, batch.idempotencyKey());
    update(digest, Long.toString(batch.captureSequence()));
    update(digest, Long.toString(batch.gameDay()));
    update(digest, batch.scanStatus().name());
    update(digest, Boolean.toString(batch.adapterEnabled()));
    update(digest, Boolean.toString(batch.baselineReady()));
    update(digest, Long.toString(batch.environmentGeneration()));
    update(digest, batch.sourceObservationHash());
    appendMarketObservations(digest, batch.rawHashObservations());
    List<String> deletionMarketIds = new ArrayList<String>(batch.deletionEvidenceMarketIds());
    java.util.Collections.sort(deletionMarketIds);
    appendStrings(digest, deletionMarketIds);
    return finish(digest);
  }

  static String lifecycleBatchRecordHash(CompanyLifecycleBatchRecordV1 record) {
    MessageDigest digest = digest();
    update(digest, "COMPANY_LIFECYCLE_BATCH_RECORD_V1");
    update(digest, record.batchHash());
    update(digest, record.policyHash());
    update(digest, Integer.toString(record.events().size()));
    for (CompanyLifecycleEventV1 event : record.events()) {
      update(digest, event.eventHash());
    }
    return finish(digest);
  }

  static String lifecycleSnapshotHash(
      List<CompanyLifecycleStateV1> states,
      List<CompanyLifecycleEventV1> events,
      List<CompanyLifecycleBatchRecordV1> batches,
      long environmentGeneration) {
    MessageDigest digest = digest();
    update(digest, "COMPANY_LIFECYCLE_SNAPSHOT_V1");
    update(digest, Long.toString(environmentGeneration));
    update(digest, Integer.toString(states.size()));
    for (CompanyLifecycleStateV1 state : states) {
      update(digest, state.stateHash());
    }
    update(digest, Integer.toString(events.size()));
    for (CompanyLifecycleEventV1 event : events) {
      update(digest, event.eventHash());
    }
    update(digest, Integer.toString(batches.size()));
    for (CompanyLifecycleBatchRecordV1 batch : batches) {
      update(digest, batch.recordHash());
    }
    return finish(digest);
  }

  static String stateHash(CompanyLifecycleStateV1 state) {
    MessageDigest digest = digest();
    update(digest, "COMPANY_LIFECYCLE_STATE_V1");
    update(digest, state.identity().companyId());
    update(digest, state.identity().aggregationKind().name());
    update(digest, state.identity().factionId());
    update(digest, state.identity().normalizedSector());
    updateOptional(digest, state.identity().independentMarketId());
    update(digest, Long.toString(state.identity().generation()));
    update(digest, state.identity().displayNameKey());
    update(digest, state.marketExistence().name());
    update(digest, state.observationQuality().name());
    update(digest, state.historyMaturity().name());
    update(digest, state.ownershipReview().name());
    update(digest, state.instrumentLifecycle().name());
    update(digest, Boolean.toString(state.listed()));
    update(digest, Long.toString(state.lifecycleVersion()));
    update(digest, Integer.toString(state.validObservationWindows()));
    update(digest, Integer.toString(state.consecutiveCompletePresentScans()));
    update(digest, Integer.toString(state.consecutiveCompleteMissingScans()));
    update(digest, Integer.toString(state.consecutiveRebirthScans()));
    update(digest, Integer.toString(state.consecutiveOwnershipStableScans()));
    update(digest, Integer.toString(state.consecutiveBelowDelistScans()));
    update(digest, Long.toString(state.lastValidObservationGameDay()));
    updateOptional(digest, state.lastSourceObservationHash());
    update(digest, state.marketFingerprintSetHash());
    update(digest, state.ownershipEvidenceHash());
    update(digest, Long.toString(state.coverage().ppm()));
    update(digest, Long.toString(state.economicFlowProxy()));
    update(digest, Long.toString(state.assetProxy()));
    appendStrings(digest, state.coveredMarketIds());
    appendMarketObservations(digest, state.marketObservations());
    appendStrings(digest, state.missingMarketIds());
    appendBlockers(digest, state.blockers());
    update(digest, state.policyHash());
    return finish(digest);
  }

  static String eventHash(CompanyLifecycleEventV1 event) {
    MessageDigest digest = digest();
    update(digest, "COMPANY_LIFECYCLE_EVENT_V1");
    update(digest, event.eventId());
    update(digest, event.idempotencyKey());
    update(digest, event.companyId());
    updateOptionalState(digest, event.beforeState());
    update(digest, event.afterState().stateHash());
    update(digest, Long.toString(event.gameDay()));
    update(digest, event.sourceObservationHash());
    update(digest, event.reasonCode().name());
    update(digest, event.policyHash());
    return finish(digest);
  }

  static String derivedKey(String domain, String first, String second) {
    MessageDigest digest = digest();
    update(digest, domain);
    update(digest, first);
    update(digest, second);
    return finish(digest);
  }

  private static void appendStrings(MessageDigest digest, Iterable<String> values) {
    List<String> copied = new ArrayList<String>();
    for (String value : values) {
      copied.add(value);
    }
    update(digest, Integer.toString(copied.size()));
    for (String value : copied) {
      update(digest, value);
    }
  }

  private static void appendBlockers(
      MessageDigest digest, Set<CompanyLifecycleBlockerV1> blockers) {
    update(digest, Integer.toString(blockers.size()));
    java.util.List<CompanyLifecycleBlockerV1> ordered =
        new java.util.ArrayList<CompanyLifecycleBlockerV1>(blockers);
    ordered.sort(
        new Comparator<CompanyLifecycleBlockerV1>() {
          @Override
          public int compare(CompanyLifecycleBlockerV1 left, CompanyLifecycleBlockerV1 right) {
            return left.name().compareTo(right.name());
          }
        });
    for (CompanyLifecycleBlockerV1 blocker : ordered) {
      update(digest, blocker.name());
    }
  }

  private static void appendMarketObservations(
      MessageDigest digest, List<CompanyMarketObservationV1> observations) {
    update(digest, Integer.toString(observations.size()));
    for (CompanyMarketObservationV1 observation : observations) {
      update(digest, observation.marketId());
      update(digest, observation.marketInstanceId());
      update(digest, observation.marketFingerprintHash());
      updateOptional(digest, observation.ownerFactionId());
      update(digest, observation.ownership().name());
      update(digest, observation.visibility().name());
      update(digest, observation.normalizedSector());
      update(digest, Boolean.toString(observation.sectorClassified()));
      update(digest, Long.toString(observation.coverage().ppm()));
      update(digest, Long.toString(observation.economicFlowProxy()));
      update(digest, Long.toString(observation.assetProxy()));
      update(digest, Boolean.toString(observation.readable()));
      update(digest, Boolean.toString(observation.activeEconomy()));
      update(digest, Long.toString(observation.marketGeneration()));
      update(digest, Boolean.toString(observation.replacementEvidence()));
    }
  }

  private static void updateOptionalState(
      MessageDigest digest, Optional<CompanyLifecycleStateV1> state) {
    if (!state.isPresent()) {
      update(digest, "none");
      return;
    }
    update(digest, "some");
    update(digest, state.get().stateHash());
  }

  private static void updateOptional(MessageDigest digest, Optional<String> value) {
    if (!value.isPresent()) {
      update(digest, "none");
      return;
    }
    update(digest, "some");
    update(digest, value.get());
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private static String finish(MessageDigest digest) {
    byte[] encoded = digest.digest();
    char[] output = new char[encoded.length * 2];
    for (int index = 0; index < encoded.length; index++) {
      int value = encoded[index] & 0xff;
      output[index * 2] = HEX[value >>> 4];
      output[index * 2 + 1] = HEX[value & 0x0f];
    }
    return new String(output);
  }
}
