/*
 * 测试职责：验证唯一 sector_bourse.save 薄物理适配器的精确 key、单次 get/put、类型拒绝和失败保留语义。
 * 边界：使用可计数丢弃式 map 与动态 SectorAPI 形状探针，不读取或修改游戏存档。
 */
package org.sectorbourse.adapters.starsector.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.campaign.SectorAPI;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.persistence.StarsectorSingleKeySnapshotStoreV1.LoadResultV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorSingleKeySnapshotStoreV1.LoadStatusV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorSingleKeySnapshotStoreV1.SaveResultV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorSingleKeySnapshotStoreV1.SaveStatusV1;

class StarsectorSingleKeySnapshotStoreV1Test {
  private static final String SNAPSHOT_KEY = "sector_bourse.save";

  @Test
  void sectorConstructorBindsExactMapOnceAndTreatsValueAsOpaqueString() {
    CountingMap persistentData = new CountingMap();
    Object foreign = new Object();
    persistentData.put("other_mod.object", foreign);
    AtomicInteger apiReads = new AtomicInteger();
    SectorAPI sector = sectorWithPersistentData(persistentData, apiReads);

    StarsectorSingleKeySnapshotStoreV1 store = new StarsectorSingleKeySnapshotStoreV1(sector);
    persistentData.resetCounts();

    assertEquals(1, apiReads.get());
    LoadResultV1 absent = store.load();
    assertEquals(LoadStatusV1.ABSENT, absent.status());
    assertFalse(absent.snapshotText().isPresent());
    assertEquals(2, apiReads.get());
    assertEquals(1L, persistentData.getCalls);
    assertEquals(0L, persistentData.putCalls);
    assertEquals(SNAPSHOT_KEY, persistentData.lastReadKey);

    String opaqueText = "not-parsed-by-physical-store";
    SaveResultV1 saved = store.save(opaqueText);
    assertEquals(SaveStatusV1.SAVED, saved.status());
    assertEquals(2L, persistentData.getCalls);
    assertEquals(1L, persistentData.putCalls);
    assertEquals(SNAPSHOT_KEY, persistentData.lastWrittenKey);
    assertEquals(opaqueText, persistentData.get(SNAPSHOT_KEY));
    assertSame(foreign, persistentData.get("other_mod.object"));
    assertEquals(3, apiReads.get());
    assertEquals(2, persistentData.size());

    LoadResultV1 loaded = store.load();
    assertEquals(LoadStatusV1.LOADED, loaded.status());
    assertEquals(opaqueText, loaded.snapshotText().get());
    assertEquals(4, apiReads.get());
  }

  @Test
  void sectorMapIdentityChangeFailsClosedWithoutTouchingBoundMap() {
    CountingMap bound = new CountingMap();
    bound.put(SNAPSHOT_KEY, "old-value");
    CountingMap replacement = new CountingMap();
    replacement.put(SNAPSHOT_KEY, "replacement-value");
    AtomicInteger apiReads = new AtomicInteger();
    SectorAPI sector = sectorWithSwitchingPersistentData(bound, replacement, apiReads);
    StarsectorSingleKeySnapshotStoreV1 store = new StarsectorSingleKeySnapshotStoreV1(sector);
    bound.resetCounts();
    replacement.resetCounts();

    LoadResultV1 load = store.load();
    SaveResultV1 save = store.save("new-value");

    assertEquals(LoadStatusV1.REJECTED, load.status());
    assertEquals(
        StarsectorSingleKeySnapshotStoreV1.MAP_IDENTITY_DIAGNOSTIC, load.diagnosticCode().get());
    assertEquals(SaveStatusV1.REJECTED, save.status());
    assertEquals(
        StarsectorSingleKeySnapshotStoreV1.MAP_IDENTITY_DIAGNOSTIC, save.diagnosticCode().get());
    assertEquals(0L, bound.getCalls);
    assertEquals(0L, bound.putCalls);
    assertEquals(0L, replacement.getCalls);
    assertEquals("old-value", bound.get(SNAPSHOT_KEY));
    assertEquals("replacement-value", replacement.get(SNAPSHOT_KEY));
    assertEquals(3, apiReads.get());
  }

  @Test
  @SuppressFBWarnings(
      value = "RC_REF_COMPARISON",
      justification = "测试明确验证仓储原样返回被写入的对象引用，避免 Integer 值相等掩盖改写。")
  void loadRejectsNonStringAndMapAccessFailureWithoutWriting() {
    CountingMap nonString = new CountingMap();
    Object invalid = Integer.valueOf(7);
    nonString.put(SNAPSHOT_KEY, invalid);
    Object foreign = new Object();
    nonString.put("foreign", foreign);
    nonString.resetCounts();
    StarsectorSingleKeySnapshotStoreV1 nonStringStore =
        new StarsectorSingleKeySnapshotStoreV1(nonString);

    LoadResultV1 rejected = nonStringStore.load();

    assertEquals(LoadStatusV1.REJECTED, rejected.status());
    assertEquals(
        StarsectorSingleKeySnapshotStoreV1.SCHEMA_DIAGNOSTIC, rejected.diagnosticCode().get());
    assertFalse(rejected.snapshotText().isPresent());
    assertEquals(1L, nonString.getCalls);
    assertEquals(0L, nonString.putCalls);
    assertSame(invalid, nonString.get(SNAPSHOT_KEY));
    assertSame(foreign, nonString.get("foreign"));

    nonString.throwOnGet = true;
    nonString.resetCounts();
    LoadResultV1 access = nonStringStore.load();
    assertEquals(LoadStatusV1.REJECTED, access.status());
    assertEquals(
        StarsectorSingleKeySnapshotStoreV1.MAP_ACCESS_DIAGNOSTIC, access.diagnosticCode().get());
    assertEquals(1L, nonString.getCalls);
    assertEquals(0L, nonString.putCalls);
  }

  @Test
  void saveWritesExactKeyOnceAndPreservesOtherKeys() {
    CountingMap persistentData = new CountingMap();
    Object foreignA = new Object();
    Object foreignB = new Object();
    persistentData.put("other_mod.a", foreignA);
    persistentData.put("other_mod.b", foreignB);
    persistentData.put(SNAPSHOT_KEY, "old-opaque-value");
    persistentData.resetCounts();
    StarsectorSingleKeySnapshotStoreV1 store =
        new StarsectorSingleKeySnapshotStoreV1(persistentData);

    SaveResultV1 saved = store.save("new-opaque-value");

    assertEquals(SaveStatusV1.SAVED, saved.status());
    assertEquals(1L, persistentData.getCalls);
    assertEquals(1L, persistentData.putCalls);
    assertEquals(SNAPSHOT_KEY, persistentData.lastReadKey);
    assertEquals(SNAPSHOT_KEY, persistentData.lastWrittenKey);
    assertEquals("new-opaque-value", persistentData.get(SNAPSHOT_KEY));
    assertSame(foreignA, persistentData.get("other_mod.a"));
    assertSame(foreignB, persistentData.get("other_mod.b"));
    assertEquals(3, persistentData.size());
  }

  @Test
  void saveRejectsNonStringAndPutFailureWithoutReplacingExistingValue() {
    CountingMap nonString = new CountingMap();
    Object invalid = new Object();
    nonString.put(SNAPSHOT_KEY, invalid);
    nonString.resetCounts();
    StarsectorSingleKeySnapshotStoreV1 nonStringStore =
        new StarsectorSingleKeySnapshotStoreV1(nonString);

    SaveResultV1 rejected = nonStringStore.save("new-value");

    assertEquals(SaveStatusV1.REJECTED, rejected.status());
    assertEquals(
        StarsectorSingleKeySnapshotStoreV1.SCHEMA_DIAGNOSTIC, rejected.diagnosticCode().get());
    assertEquals(1L, nonString.getCalls);
    assertEquals(0L, nonString.putCalls);
    assertSame(invalid, nonString.get(SNAPSHOT_KEY));

    CountingMap failingPut = new CountingMap();
    failingPut.put(SNAPSHOT_KEY, "old-value");
    Object foreign = new Object();
    failingPut.put("foreign", foreign);
    failingPut.resetCounts();
    failingPut.throwOnPut = true;
    StarsectorSingleKeySnapshotStoreV1 failingPutStore =
        new StarsectorSingleKeySnapshotStoreV1(failingPut);

    SaveResultV1 putFailure = failingPutStore.save("new-value");

    assertEquals(SaveStatusV1.REJECTED, putFailure.status());
    assertEquals(
        StarsectorSingleKeySnapshotStoreV1.MAP_ACCESS_DIAGNOSTIC,
        putFailure.diagnosticCode().get());
    assertEquals(1L, failingPut.getCalls);
    assertEquals(1L, failingPut.putCalls);
    assertEquals("old-value", failingPut.get(SNAPSHOT_KEY));
    assertSame(foreign, failingPut.get("foreign"));

    CountingMap failingGet = new CountingMap();
    failingGet.put(SNAPSHOT_KEY, "old-value");
    failingGet.resetCounts();
    failingGet.throwOnGet = true;
    StarsectorSingleKeySnapshotStoreV1 failingGetStore =
        new StarsectorSingleKeySnapshotStoreV1(failingGet);
    SaveResultV1 getFailure = failingGetStore.save("new-value");
    assertEquals(SaveStatusV1.REJECTED, getFailure.status());
    assertEquals(
        StarsectorSingleKeySnapshotStoreV1.MAP_ACCESS_DIAGNOSTIC,
        getFailure.diagnosticCode().get());
    assertEquals(1L, failingGet.getCalls);
    assertEquals(0L, failingGet.putCalls);
    failingGet.throwOnGet = false;
    assertEquals("old-value", failingGet.get(SNAPSHOT_KEY));
  }

  @Test
  void ownerThreadAndNullInputChecksFailWithoutTouchingMap() throws Exception {
    CountingMap persistentData = new CountingMap();
    persistentData.put(SNAPSHOT_KEY, "old-value");
    persistentData.resetCounts();
    StarsectorSingleKeySnapshotStoreV1 store =
        new StarsectorSingleKeySnapshotStoreV1(persistentData);

    assertThrows(NullPointerException.class, () -> store.save(null));
    assertEquals(0L, persistentData.getCalls);
    assertEquals(0L, persistentData.putCalls);

    AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
    Thread worker =
        new Thread(
            () -> {
              try {
                store.load();
              } catch (Throwable caught) {
                failure.set(caught);
              }
            });
    worker.start();
    worker.join();

    assertTrue(failure.get() instanceof IllegalStateException);

    AtomicReference<Throwable> saveFailure = new AtomicReference<Throwable>();
    Thread saveWorker =
        new Thread(
            () -> {
              try {
                store.save("new-value");
              } catch (Throwable caught) {
                saveFailure.set(caught);
              }
            });
    saveWorker.start();
    saveWorker.join();

    assertTrue(saveFailure.get() instanceof IllegalStateException);
    assertEquals(0L, persistentData.getCalls);
    assertEquals(0L, persistentData.putCalls);
    assertEquals("old-value", persistentData.get(SNAPSHOT_KEY));
  }

  private static SectorAPI sectorWithPersistentData(
      Map<String, Object> persistentData, AtomicInteger reads) {
    return (SectorAPI)
        Proxy.newProxyInstance(
            SectorAPI.class.getClassLoader(),
            new Class<?>[] {SectorAPI.class},
            (proxy, method, args) -> {
              if ("getPersistentData".equals(method.getName())) {
                reads.incrementAndGet();
                return persistentData;
              }
              if ("toString".equals(method.getName())) {
                return "SingleKeySnapshotSector";
              }
              if ("hashCode".equals(method.getName())) {
                return Integer.valueOf(System.identityHashCode(proxy));
              }
              if ("equals".equals(method.getName())) {
                return Boolean.valueOf(proxy == args[0]);
              }
              throw new UnsupportedOperationException(method.getName());
            });
  }

  private static SectorAPI sectorWithSwitchingPersistentData(
      Map<String, Object> first, Map<String, Object> replacement, AtomicInteger reads) {
    return (SectorAPI)
        Proxy.newProxyInstance(
            SectorAPI.class.getClassLoader(),
            new Class<?>[] {SectorAPI.class},
            (proxy, method, args) -> {
              if ("getPersistentData".equals(method.getName())) {
                return reads.incrementAndGet() == 1 ? first : replacement;
              }
              if ("toString".equals(method.getName())) {
                return "SwitchingSingleKeySnapshotSector";
              }
              if ("hashCode".equals(method.getName())) {
                return Integer.valueOf(System.identityHashCode(proxy));
              }
              if ("equals".equals(method.getName())) {
                return Boolean.valueOf(proxy == args[0]);
              }
              throw new UnsupportedOperationException(method.getName());
            });
  }

  private static final class CountingMap extends LinkedHashMap<String, Object> {
    private static final long serialVersionUID = 1L;

    private long getCalls;
    private long putCalls;
    private String lastReadKey;
    private String lastWrittenKey;
    private boolean throwOnGet;
    private boolean throwOnPut;

    @Override
    public Object get(Object key) {
      getCalls++;
      lastReadKey = (String) key;
      if (throwOnGet) {
        throw new IllegalStateException("get failed");
      }
      return super.get(key);
    }

    @Override
    public Object put(String key, Object value) {
      putCalls++;
      lastWrittenKey = key;
      if (throwOnPut) {
        throw new IllegalStateException("put failed");
      }
      return super.put(key, value);
    }

    private void resetCounts() {
      getCalls = 0L;
      putCalls = 0L;
      lastReadKey = null;
      lastWrittenKey = null;
    }
  }
}
