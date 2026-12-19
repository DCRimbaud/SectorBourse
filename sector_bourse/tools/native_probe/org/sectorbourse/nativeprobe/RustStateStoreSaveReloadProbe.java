/*
 * 职责：在丢弃式游戏 StateStore map 上验证 Rust authority snapshot 的保存、重绑定和恢复。
 * 边界：使用真实适配器类和真实 release DLL，但不启动 Starsector，也不访问正式存档。
 * 失败语义：任一六域写入、Rust HISTORY 解码、Java snapshot 恢复或 Rust owner 恢复失败都 fail closed。
 */
package org.sectorbourse.nativeprobe;

import com.fs.starfarer.api.campaign.SectorAPI;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.TreeMap;
import org.sectorbourse.adapters.starsector.market.StarsectorRuntimeCompositionIdentityPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorLedgerDigestPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingAuthorityV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorPersistentDataStateStore;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimePersistenceCoordinator;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.persistence.CompatibilitySeal;
import org.sectorbourse.contracts.persistence.DiagnosticsSummary;
import org.sectorbourse.contracts.persistence.EconomySampleSeal;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.LoadStatus;
import org.sectorbourse.contracts.persistence.RiskPolicy;
import org.sectorbourse.contracts.persistence.RootMetadata;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.persistence.SaveWriteModeV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;

/** Rust 权威 StateStore 往返探针。 */
public final class RustStateStoreSaveReloadProbe {
  private static final String ACCOUNT_ID = "acct-beta";
  private static final String INSTRUMENT_ID = "equity:bbb";
  private static final GenerationId GENERATION = GenerationId.of(1L);
  private static final String HASH_A =
      "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

  private RustStateStoreSaveReloadProbe() {}

  /**
   * 运行一次真实 StateStore map 的 Rust authority 保存/重载。
   *
   * @return 稳定探针摘要
   */
  public static String run() {
    Map<String, Object> storage = new TreeMap<String, Object>();
    SectorAPI sector = sectorWith(storage);
    StarsectorPersistentDataStateStore stateStore =
        new StarsectorPersistentDataStateStore(sector);
    CoreSessionRuntime marketSource = LiveRuntimeParityProbe.createJavaRuntime();
    RustTradingAuthorityV1 authority = null;
    CoreSessionRuntimePersistenceCoordinator coordinator = null;
    try {
      String journal = emptyJournal();
      coordinator =
          CoreSessionRuntimePersistenceCoordinator.createFresh(
              stateStore,
              marketSource,
              journal,
              "rust-state-save-probe",
              metadata(42L, "save-probe"));
      authority = RustTradingAuthorityV1.initialize(coordinator.runtime(), ACCOUNT_ID);
      authority.initializeStage5FundRuntime("rust-state-save-probe-fund-runtime-v1");
      authority.submit(
          new OrderSubmissionCommandV1(
              ACCOUNT_ID,
              INSTRUMENT_ID,
              OrderType.MARKET,
              OrderSide.BUY,
              org.sectorbourse.contracts.market.Quantity.ofUnits(1L),
              null,
              null,
              null,
              org.sectorbourse.contracts.order.TimeInForce.GTC,
              GENERATION,
              "rust-state-save-probe-buy",
              0L));
      if (!coordinator.runtime().advanceToNextExecutionTick()) {
        throw new IllegalStateException("Java market did not advance for save probe");
      }
      authority.afterJavaMarketAdvanced();
      String rustSnapshot = authority.canonicalSnapshotJson();
      coordinator.bindRustLiveSnapshot(rustSnapshot);
      SaveAttemptResult saved =
          coordinator.save(
              "rust-state-save-probe-save",
              metadata(42L, "save-probe"),
              SaveWriteModeV1.ORDINARY,
              null,
              null);
      if (!saved.confirmed()) {
        throw new IllegalStateException(
            "Rust StateStore save was not confirmed: "
                + saved.diagnosticCode().orElse(saved.phase().name()));
      }
      coordinator.close();
      coordinator = null;
      authority.close();
      authority = null;

      StarsectorPersistentDataStateStore rebound =
          new StarsectorPersistentDataStateStore(sectorWith(storage));
      LoadOutcome loaded = rebound.load();
      if (loaded.status() != LoadStatus.ACTIVE
          || loaded.selectedPartTexts().isEmpty()
          || !loaded.root().isPresent()) {
        throw new IllegalStateException(
            "Rust StateStore reload did not select an active generation");
      }
      CoreSessionRuntimePersistenceCoordinator restored =
          CoreSessionRuntimePersistenceCoordinator.restore(
              rebound,
              loaded,
              StarsectorLedgerDigestPortV1.INSTANCE,
              StarsectorRuntimeCompositionIdentityPortV1.INSTANCE);
      try {
        String restoredSnapshot = restored.rustLiveSnapshotText();
        if (!rustSnapshot.equals(restoredSnapshot)) {
          throw new IllegalStateException("Rust HISTORY snapshot changed across reload");
        }
        RustTradingAuthorityV1 restoredAuthority =
            RustTradingAuthorityV1.restore(restored.runtime(), ACCOUNT_ID, restoredSnapshot);
        try {
          CashTradingAccountReadViewV1 account =
              restoredAuthority.cashSession().readAccount(ACCOUNT_ID);
          if (account.positions().isEmpty()) {
            throw new IllegalStateException("Rust authority position disappeared across reload");
          }
          return "RUST_STATE_STORE_RELOAD=PASS generation="
              + loaded.selectedGeneration().get().generationId().value()
              + " positions="
              + account.positions().size()
              + " tick="
              + restoredAuthority.observation().tick();
        } finally {
          restoredAuthority.close();
        }
      } finally {
        restored.close();
      }
    } finally {
      if (authority != null) {
        authority.close();
      }
      if (coordinator != null) {
        coordinator.close();
      }
    }
  }

  private static SectorAPI sectorWith(Map<String, Object> storage) {
    return (SectorAPI)
        Proxy.newProxyInstance(
            SectorAPI.class.getClassLoader(),
            new Class<?>[] {SectorAPI.class},
            (proxy, method, arguments) -> {
              if ("getPersistentData".equals(method.getName())) {
                return storage;
              }
              if ("toString".equals(method.getName())) {
                return "SectorBourse discardable StateStore proxy";
              }
              if ("hashCode".equals(method.getName())) {
                return Integer.valueOf(System.identityHashCode(proxy));
              }
              if ("equals".equals(method.getName())) {
                return Boolean.valueOf(proxy == arguments[0]);
              }
              throw new UnsupportedOperationException(
                  "unexpected SectorAPI call in save probe: " + method.getName());
            });
  }

  private static String emptyJournal() {
    return org.sectorbourse.adapters.persistence.memory.SectorBourseJournalCodec.encode(
        new SectorBourseJournalSnapshotV1(
            new OpeningBalanceIntentJournalSnapshotV1(
                "save-probe", java.util.Collections.emptyList())));
  }

  private static RootMetadata metadata(long gameDay, String openingBasisId) {
    Map<String, Integer> extensions = new TreeMap<String, Integer>();
    extensions.put("compatibility", Integer.valueOf(1));
    extensions.put("diagnostics", Integer.valueOf(1));
    extensions.put("economy_sample", Integer.valueOf(1));
    CompatibilitySeal compatibility =
        new CompatibilitySeal(
            1,
            "C1",
            "0.98a-RC8",
            HASH_A,
            HASH_A,
            HASH_A);
    return new RootMetadata(
        "0.3.1-stage3-preview",
        "save-probe-lineage",
        "save-probe-branch",
        openingBasisId,
        extensions,
        compatibility,
        new RiskPolicy("risk-v1", 10, false),
        new EconomySampleSeal(
            "save-probe-economy", gameDay, HASH_A),
        new DiagnosticsSummary(
            1,
            "save-probe-diagnostics",
            HASH_A,
            gameDay),
        gameDay);
  }
}
