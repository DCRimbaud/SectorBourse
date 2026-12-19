/*
 * 测试职责：用可变和弱一致 Object map 模拟真实 Campaign persistent map 的差异行为。
 * 关键覆盖：外部键保留、SXB 非字符串值立即失败、映射身份替换、访问异常以及
 * containsKey 与 get 不一致。
 * 失败不变量：任何未检查 map 异常都必须收敛为稳定诊断，不得误删其他 namespace 或静默修复。
 * 边界：真实游戏 map 的刷盘、并发时序和弱一致实现仍需游戏副本验证。
 * 最近修改：2026-12-05。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.PersistentDataStateStore;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.LoadStatus;
import org.sectorbourse.contracts.persistence.SaveAttemptPhase;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.persistence.StateStore;

/** 游戏持有的可变与弱一致 Object map conformance 测试。 */
class PersistentDataMapConformanceTest {
  @Test
  void everyNonStringSxbValueBlocksWithoutCoercionOrForeignMutation() {
    Object[] unsupportedValues =
        new Object[] {
          null,
          Integer.valueOf(7),
          new LinkedHashMap<String, Object>(),
          new ArrayList<String>(),
          new Object(),
          new byte[] {1, 2, 3}
        };
    for (Object unsupported : unsupportedValues) {
      Map<String, Object> source = new LinkedHashMap<String, Object>();
      Object foreign = new Object();
      source.put("other_mod.object", foreign);
      source.put("sector_bourse.unsupported", unsupported);
      PersistentDataStateStore store = new PersistentDataStateStore(() -> source);

      LoadOutcome loaded = store.load();
      SaveAttemptResult saved =
          store.save(
              StateStoreTestFixtures.request(
                  "conformance-type", StateStoreTestFixtures.standardParts("type"), null));

      assertEquals(LoadStatus.READ_ONLY_BLOCKED, loaded.status());
      assertEquals(PersistentDataStateStore.SCHEMA_DIAGNOSTIC, loaded.diagnosticCode().get());
      assertEquals(SaveAttemptPhase.SAVE_SKIPPED_READ_ONLY, saved.phase());
      assertEquals(PersistentDataStateStore.SCHEMA_DIAGNOSTIC, saved.diagnosticCode().get());
      assertSame(foreign, source.get("other_mod.object"));
      assertTrue(source.get("sector_bourse.unsupported") == unsupported);
      assertFalse(source.containsKey(StateStore.ROOT_KEY));
    }
  }

  @Test
  void unmodifiableMapFailsClosedWithoutLeakingUnsupportedOperationException() {
    Map<String, Object> source = Collections.unmodifiableMap(new LinkedHashMap<String, Object>());
    PersistentDataStateStore store = new PersistentDataStateStore(() -> source);

    assertEquals(LoadStatus.NEW, store.load().status());
    SaveAttemptResult first =
        store.save(
            StateStoreTestFixtures.request(
                "conformance-immutable", StateStoreTestFixtures.standardParts("immutable"), null));
    SaveAttemptResult second =
        store.save(
            StateStoreTestFixtures.request(
                "conformance-immutable-repeat",
                StateStoreTestFixtures.standardParts("immutable-repeat"),
                null));

    assertEquals(SaveAttemptPhase.WRITE_LOCKED_UNTIL_RELOAD, first.phase());
    assertTrue(first.writeBarrierHeld());
    assertFalse(first.retryAllowed());
    assertEquals("SXB-SAVE-ROLLBACK-WRITE", first.diagnosticCode().get());
    assertEquals(first, second);
    assertTrue(source.isEmpty());
    assertEquals(LoadStatus.READ_ONLY_BLOCKED, store.load().status());
  }

  @Test
  void entrySetFailureAfterPreflightLatchesMapAccessWithoutUncheckedException() {
    ConfigurableFaultMap source = new ConfigurableFaultMap();
    source.throwOnEntrySetCall(2);
    PersistentDataStateStore store = new PersistentDataStateStore(source::asObjectMap);

    LoadOutcome blocked = store.load();
    LoadOutcome repeated = store.load();

    assertEquals(LoadStatus.READ_ONLY_BLOCKED, blocked.status());
    assertEquals(PersistentDataStateStore.MAP_ACCESS_DIAGNOSTIC, blocked.diagnosticCode().get());
    assertEquals(blocked.status(), repeated.status());
    assertEquals(blocked.diagnosticCode(), repeated.diagnosticCode());
    assertEquals(2, source.entrySetCalls());
    assertFalse(source.containsKey(StateStore.ROOT_KEY));
  }

  @Test
  void containsKeyGetDisagreementLocksBeforeAnotherWrite() {
    Map<String, Object> storage = new LinkedHashMap<String, Object>();
    PersistentDataStateStore seed = new PersistentDataStateStore(() -> storage);
    assertTrue(
        seed.save(
                StateStoreTestFixtures.request(
                    "conformance-mismatch-seed",
                    StateStoreTestFixtures.standardParts("mismatch-seed"),
                    null))
            .confirmed());
    String rootBefore = (String) storage.get(StateStore.ROOT_KEY);
    ConfigurableFaultMap source = new ConfigurableFaultMap(storage);
    source.hideRootPresence(true);
    PersistentDataStateStore store = new PersistentDataStateStore(source::asObjectMap);

    SaveAttemptResult result =
        store.save(
            StateStoreTestFixtures.request(
                "conformance-mismatch", StateStoreTestFixtures.standardParts("mismatch"), null));

    assertEquals(SaveAttemptPhase.WRITE_LOCKED_UNTIL_RELOAD, result.phase());
    assertTrue(result.writeBarrierHeld());
    assertFalse(result.retryAllowed());
    assertEquals("SXB-SAVE-STATE-SNAPSHOT", result.diagnosticCode().get());
    assertEquals(rootBefore, storage.get(StateStore.ROOT_KEY));
    assertEquals(LoadStatus.READ_ONLY_BLOCKED, store.load().status());
  }

  @Test
  void rootGetFailureReturnsStructuredBlockedLoad() {
    ConfigurableFaultMap source = new ConfigurableFaultMap();
    source.throwOnRootGet(true);
    PersistentDataStateStore store = new PersistentDataStateStore(source::asObjectMap);

    LoadOutcome blocked = store.load();

    assertEquals(LoadStatus.READ_ONLY_BLOCKED, blocked.status());
    assertEquals("SXB-SAVE-READ", blocked.diagnosticCode().get());
    assertTrue(source.asObjectMap().isEmpty());
  }

  @Test
  void weaklyConsistentTraversalLatchesMapUnstableWithoutStateAccess() {
    ConfigurableFaultMap source = new ConfigurableFaultMap();
    source.alternateForeignEntry(true);
    PersistentDataStateStore store = new PersistentDataStateStore(source::asObjectMap);

    LoadOutcome blocked = store.load();
    LoadOutcome repeated = store.load();

    assertEquals(LoadStatus.READ_ONLY_BLOCKED, blocked.status());
    assertEquals(PersistentDataStateStore.MAP_UNSTABLE_DIAGNOSTIC, blocked.diagnosticCode().get());
    assertEquals(blocked.status(), repeated.status());
    assertEquals(blocked.diagnosticCode(), repeated.diagnosticCode());
    assertEquals(2, source.entrySetCalls());
    assertFalse(source.containsKey(StateStore.ROOT_KEY));
  }

  @Test
  void saveAttemptDelegateFailureHoldsWriteBarrierWithoutPublishingRoot() {
    ConfigurableFaultMap source = new ConfigurableFaultMap();
    source.throwOnEntrySetCall(3);
    PersistentDataStateStore store = new PersistentDataStateStore(source::asObjectMap);

    SaveAttemptResult result =
        store.saveWithAttempt(
            StateStoreTestFixtures.request(
                "placeholder", StateStoreTestFixtures.standardParts("delegate-failure"), null),
            "conformance",
            1L);

    assertEquals(SaveAttemptPhase.WRITE_LOCKED_UNTIL_RELOAD, result.phase());
    assertTrue(result.writeBarrierHeld());
    assertFalse(result.retryAllowed());
    assertEquals(PersistentDataStateStore.MAP_ACCESS_DIAGNOSTIC, result.diagnosticCode().get());
    assertEquals(3, source.entrySetCalls());
    assertFalse(source.containsKey(StateStore.ROOT_KEY));
  }

  /** 基于 LinkedHashMap 且可注入确定性弱一致与访问故障的 Object map。 */
  private static final class ConfigurableFaultMap extends AbstractMap<String, Object> {
    private final Map<String, Object> delegate;
    private int entrySetCalls;
    private int throwOnEntrySetCall;
    private boolean hideRootPresence;
    private boolean throwOnRootGet;
    private boolean alternateForeignEntry;

    private ConfigurableFaultMap() {
      this(new LinkedHashMap<String, Object>());
    }

    private ConfigurableFaultMap(Map<String, Object> delegate) {
      this.delegate = delegate;
    }

    private void throwOnEntrySetCall(int call) {
      this.throwOnEntrySetCall = call;
    }

    private void hideRootPresence(boolean enabled) {
      this.hideRootPresence = enabled;
    }

    private void throwOnRootGet(boolean enabled) {
      this.throwOnRootGet = enabled;
    }

    private void alternateForeignEntry(boolean enabled) {
      this.alternateForeignEntry = enabled;
    }

    private int entrySetCalls() {
      return entrySetCalls;
    }

    private Map<String, Object> asObjectMap() {
      return this;
    }

    @Override
    public Object get(Object key) {
      if (throwOnRootGet && StateStore.ROOT_KEY.equals(key)) {
        throw new ConcurrentModificationException("injected root get failure");
      }
      return delegate.get(key);
    }

    @Override
    public boolean containsKey(Object key) {
      if (hideRootPresence && StateStore.ROOT_KEY.equals(key)) {
        return false;
      }
      return delegate.containsKey(key);
    }

    @Override
    public Object put(String key, Object value) {
      return delegate.put(key, value);
    }

    @Override
    public Object remove(Object key) {
      return delegate.remove(key);
    }

    @Override
    public Set<Entry<String, Object>> entrySet() {
      entrySetCalls++;
      if (throwOnEntrySetCall > 0 && entrySetCalls == throwOnEntrySetCall) {
        throw new ConcurrentModificationException("injected entry traversal failure");
      }
      if (alternateForeignEntry && (entrySetCalls & 1) == 1) {
        Map<String, Object> alternate = new LinkedHashMap<String, Object>(delegate);
        alternate.put("other_mod.weak", new Object());
        return Collections.unmodifiableMap(alternate).entrySet();
      }
      return delegate.entrySet();
    }
  }
}
