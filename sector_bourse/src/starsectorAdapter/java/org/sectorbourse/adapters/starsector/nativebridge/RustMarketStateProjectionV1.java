/*
 * 职责：定义 terminal 只读会话从 Rust committed market owner 获取市场投影的窄端口。
 * 边界：只暴露已提交值，不提供任何 quote、tick 或日切写入。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;

interface RustMarketStateProjectionV1 {
  SessionRuntimeIdentityV1 identity();

  ViewV1 readMarketView();

  List<CommittedPriceSampleV1> readPriceHistory(String instrumentId, int maximumSamples);

  Optional<CompanyLifecycleStateV1> companyForInstrument(String instrumentId);

  Optional<CompanyNewsArchiveSnapshotV1> companyNewsArchive();

  Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger();

  final class ViewV1 {
    private final FillStagedCommitMarketStateV1 primary;
    private final Map<String, FillStagedCommitMarketStateV1> markets;
    private final Map<String, Price> previousCleanMarks;
    private final Map<String, List<Price>> recentCleanMarks;
    private final String revisionKey;

    ViewV1(
        FillStagedCommitMarketStateV1 primary,
        Map<String, FillStagedCommitMarketStateV1> markets,
        Map<String, Price> previousCleanMarks,
        Map<String, List<Price>> recentCleanMarks,
        String revisionKey) {
      this.primary = Objects.requireNonNull(primary, "primary");
      this.markets =
          Collections.unmodifiableMap(
              new java.util.TreeMap<String, FillStagedCommitMarketStateV1>(
                  Objects.requireNonNull(markets, "markets")));
      this.previousCleanMarks =
          Collections.unmodifiableMap(
              new java.util.TreeMap<String, Price>(
                  Objects.requireNonNull(previousCleanMarks, "previousCleanMarks")));
      java.util.TreeMap<String, List<Price>> copiedRecent =
          new java.util.TreeMap<String, List<Price>>();
      for (Map.Entry<String, List<Price>> entry : recentCleanMarks.entrySet()) {
        copiedRecent.put(
            entry.getKey(), Collections.unmodifiableList(new ArrayList<Price>(entry.getValue())));
      }
      this.recentCleanMarks = Collections.unmodifiableMap(copiedRecent);
      this.revisionKey = Objects.requireNonNull(revisionKey, "revisionKey");
    }

    FillStagedCommitMarketStateV1 primary() {
      return primary;
    }

    Map<String, FillStagedCommitMarketStateV1> markets() {
      return markets;
    }

    Map<String, Price> previousCleanMarks() {
      return previousCleanMarks;
    }

    Map<String, List<Price>> recentCleanMarks() {
      return recentCleanMarks;
    }

    String revisionKey() {
      return revisionKey;
    }
  }
}
