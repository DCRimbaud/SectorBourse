// 索引合约的规范 SHA-256 哈希编码器，覆盖策略、成分快照、合格宇宙、命令、成分集、读模型与事件。
// 编码契约：域标签加长度前缀 UTF-8 字段，可选值以 none/some 标记编码，字段顺序构成跨版本 ABI。
// 合格宇宙编码前按公司标识排序并拒绝重复公司，生命周期阻塞项按名称排序写入。
// 风险：任何标签、字段顺序或排序规则变更都会改变全部下游哈希，必须同步升级 schema 版本。

package org.sectorbourse.contracts.index;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;

/** 索引契约的包级私有规范哈希编码器。 */
final class IndexCanonicalHash {
  private static final char[] HEX = "0123456789abcdef".toCharArray();
  private static final Comparator<CompanyLifecycleBlockerV1> BLOCKER_ORDER =
      new Comparator<CompanyLifecycleBlockerV1>() {
        @Override
        public int compare(CompanyLifecycleBlockerV1 left, CompanyLifecycleBlockerV1 right) {
          return left.name().compareTo(right.name());
        }
      };

  private IndexCanonicalHash() {}

  static String policyHash(IndexPolicyV1 policy) {
    MessageDigest digest = digest();
    update(digest, "INDEX_POLICY_V1");
    update(digest, Integer.toString(policy.schemaVersion()));
    update(digest, Integer.toString(policy.canonicalEncodingVersion()));
    update(digest, policy.indexId());
    update(digest, Long.toString(policy.baseLevel().raw()));
    update(digest, Long.toString(policy.baseDivisor().raw()));
    update(digest, policy.minimumQuality().name());
    update(digest, policy.minimumHistoryMaturity().name());
    update(digest, Integer.toString(policy.recoveryConsecutiveValidScans()));
    update(digest, Long.toString(policy.minimumMarkCoverage().ppm()));
    return finish(digest);
  }

  static String snapshotHash(IndexConstituentSnapshotV1 snapshot) {
    MessageDigest digest = digest();
    update(digest, "INDEX_CONSTITUENT_SNAPSHOT_V1");
    update(digest, snapshot.indexId());
    update(digest, Long.toString(snapshot.gameDay()));
    update(digest, Boolean.toString(snapshot.complete()));
    update(digest, snapshot.sourceHash());
    update(digest, Integer.toString(snapshot.constituents().size()));
    for (IndexConstituentInputV1 constituent : snapshot.constituents()) {
      update(digest, constituent.companyId());
      update(digest, constituent.instrumentId());
      update(digest, Boolean.toString(constituent.known()));
      update(digest, Boolean.toString(constituent.listed()));
      update(digest, Boolean.toString(constituent.playerOwned()));
      update(digest, Boolean.toString(constituent.instrumentTradable()));
      update(digest, Long.toString(constituent.freeFloat().units()));
      update(digest, constituent.quality().name());
      update(digest, constituent.maturity().name());
      updateBlockers(digest, constituent.blockers());
      update(digest, constituent.companyStateHash());
      update(digest, constituent.sourceHash());
    }
    return finish(digest);
  }

  static String eligibleUniverseHash(List<IndexConstituentInputV1> constituents) {
    List<IndexConstituentInputV1> ordered = new ArrayList<IndexConstituentInputV1>(constituents);
    Collections.sort(
        ordered,
        new Comparator<IndexConstituentInputV1>() {
          @Override
          public int compare(IndexConstituentInputV1 left, IndexConstituentInputV1 right) {
            return left.companyId().compareTo(right.companyId());
          }
        });
    requireUniqueCompanies(ordered);
    MessageDigest digest = digest();
    update(digest, "INDEX_ELIGIBLE_UNIVERSE_V1");
    update(digest, Integer.toString(ordered.size()));
    for (IndexConstituentInputV1 constituent : ordered) {
      update(digest, constituent.companyId());
      update(digest, constituent.instrumentId());
      update(digest, Long.toString(constituent.freeFloat().units()));
    }
    return finish(digest);
  }

  static String eligibleUniverseHashFromConstituents(List<IndexConstituentV1> constituents) {
    List<IndexConstituentV1> ordered = new ArrayList<IndexConstituentV1>(constituents);
    Collections.sort(
        ordered,
        new Comparator<IndexConstituentV1>() {
          @Override
          public int compare(IndexConstituentV1 left, IndexConstituentV1 right) {
            return left.companyId().compareTo(right.companyId());
          }
        });
    TreeSet<String> companyIds = new TreeSet<String>();
    MessageDigest digest = digest();
    update(digest, "INDEX_ELIGIBLE_UNIVERSE_V1");
    update(digest, Integer.toString(ordered.size()));
    for (IndexConstituentV1 constituent : ordered) {
      if (!companyIds.add(constituent.companyId())) {
        throw new IllegalArgumentException("eligible universe has duplicate company identities");
      }
      update(digest, constituent.companyId());
      update(digest, constituent.instrumentId());
      update(digest, Long.toString(constituent.freeFloat().units()));
    }
    return finish(digest);
  }

  static String commandHash(IndexUpdateCommandV1 command) {
    MessageDigest digest = digest();
    update(digest, "INDEX_UPDATE_COMMAND_V1");
    update(digest, command.idempotencyKey());
    update(digest, command.indexId());
    update(digest, Long.toString(command.gameDay()));
    update(digest, command.marketClock().marketEvidenceHash());
    update(digest, command.policyHash());
    update(digest, Boolean.toString(command.rebalance()));
    return finish(digest);
  }

  static String constituentSetHash(List<IndexConstituentV1> constituents) {
    MessageDigest digest = digest();
    update(digest, "INDEX_CONSTITUENT_SET_V1");
    update(digest, Integer.toString(constituents.size()));
    for (IndexConstituentV1 constituent : constituents) {
      update(digest, constituent.companyId());
      update(digest, constituent.instrumentId());
      update(digest, Long.toString(constituent.freeFloat().units()));
      update(digest, Long.toString(constituent.cleanMark().raw()));
      update(digest, Long.toString(constituent.freeFloatMarketCapRaw()));
      update(digest, Long.toString(constituent.weightPpm().ppm()));
      update(digest, constituent.markQuoteHash());
      update(digest, constituent.companyStateHash());
    }
    return finish(digest);
  }

  static String readModelHash(IndexReadModelV1 state) {
    MessageDigest digest = digest();
    update(digest, "INDEX_READ_MODEL_V1");
    update(digest, state.indexId());
    update(digest, Long.toString(state.baseLevel().raw()));
    update(digest, state.status().name());
    updateOptionalLong(digest, state.level().isPresent() ? state.level().get().raw() : null);
    updateOptionalLong(digest, state.divisor().isPresent() ? state.divisor().get().raw() : null);
    updateOptionalLong(
        digest,
        state.totalFreeFloatMarketCapRaw().isPresent()
            ? state.totalFreeFloatMarketCapRaw().get()
            : null);
    update(digest, state.constituentSetHash());
    update(digest, Long.toString(state.gameDay()));
    update(digest, Long.toString(state.marketTick()));
    update(digest, state.clockHash());
    update(digest, state.sourceHash());
    update(digest, state.policyHash());
    update(digest, Integer.toString(state.recoveryValidScans()));
    update(digest, Integer.toString(state.eligibleConstituentCount()));
    update(digest, Integer.toString(state.coveredConstituentCount()));
    update(digest, Long.toString(state.coveragePpm().ppm()));
    update(digest, state.eligibleUniverseHash());
    return finish(digest);
  }

  static String eventHash(IndexEventV1 event) {
    MessageDigest digest = digest();
    update(digest, "INDEX_EVENT_V1");
    update(digest, event.eventId());
    update(digest, event.idempotencyKey());
    update(digest, event.indexId());
    updateOptionalState(digest, event.beforeState());
    update(digest, event.afterState().readModelHash());
    update(digest, Long.toString(event.gameDay()));
    update(digest, Long.toString(event.marketTick()));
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

  private static void updateBlockers(
      MessageDigest digest, Set<CompanyLifecycleBlockerV1> blockers) {
    List<CompanyLifecycleBlockerV1> ordered = new ArrayList<CompanyLifecycleBlockerV1>(blockers);
    ordered.sort(BLOCKER_ORDER);
    update(digest, Integer.toString(ordered.size()));
    for (CompanyLifecycleBlockerV1 blocker : ordered) {
      update(digest, blocker.name());
    }
  }

  private static void requireUniqueCompanies(List<IndexConstituentInputV1> constituents) {
    TreeSet<String> companyIds = new TreeSet<String>();
    for (IndexConstituentInputV1 constituent : constituents) {
      if (!companyIds.add(constituent.companyId())) {
        throw new IllegalArgumentException("eligible universe has duplicate company identities");
      }
    }
  }

  private static void updateOptionalLong(MessageDigest digest, Long value) {
    if (value == null) {
      update(digest, "none");
    } else {
      update(digest, "some");
      update(digest, Long.toString(value.longValue()));
    }
  }

  private static void updateOptionalState(MessageDigest digest, Optional<IndexReadModelV1> state) {
    if (!state.isPresent()) {
      update(digest, "none");
      return;
    }
    update(digest, "some");
    update(digest, state.get().readModelHash());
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
