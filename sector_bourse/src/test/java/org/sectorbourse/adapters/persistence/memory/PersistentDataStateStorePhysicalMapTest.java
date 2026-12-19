/*
 * 测试职责：使用丢弃式 Object map 验证物理 StateStore 的身份、String-only 与发布顺序。
 * 关键覆盖：六域 root-last、稳定双读、保存失败回滚、弱一致读回和永久写锁。
 * 失败不变量：map 操作异常或 root 不确定时不得暴露已发布半状态，也不得允许后续写入。
 * 边界：不读取真实游戏存档或游戏安装，不证明 Starsector 物理崩溃原子性。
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
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.PersistentDataStateStore;
import org.sectorbourse.adapters.persistence.projection.PersistentTextCompressionV1;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.LoadStatus;
import org.sectorbourse.contracts.persistence.SaveAttemptPhase;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.persistence.StateStore;

/** 纯 Java physical Object map StateStore 接线的可执行证据。 */
class PersistentDataStateStorePhysicalMapTest {
  @Test
  void sixDomainsAreMappedBeforeRootAndStableReadbackReturnsExactTexts() {
    PhysicalMap physicalMap = new PhysicalMap();
    PersistentDataStateStore store = new PersistentDataStateStore(physicalMap::asObjectMap);
    EnumMap<GenerationDomain, String> parts =
        StateStoreTestFixtures.standardParts("physical-six-domain");

    SaveAttemptResult result =
        store.save(StateStoreTestFixtures.request("attempt-physical-six", parts, null));

    assertEquals(SaveAttemptPhase.CONFIRMED, result.phase());
    GenerationId generationId = GenerationId.of(1L);
    List<String> expectedWrites = new ArrayList<String>();
    for (GenerationDomain domain : GenerationDomain.values()) {
      String key = domain.key(generationId);
      expectedWrites.add(key);
      assertEquals(parts.get(domain), physicalMap.get(key));
    }
    expectedWrites.add(StateStore.ROOT_KEY);
    assertEquals(expectedWrites, physicalMap.putKeys());
    assertEquals(StateStore.ROOT_KEY, physicalMap.putKeys().get(physicalMap.putKeys().size() - 1));

    LoadOutcome loaded = store.load();
    assertEquals(LoadStatus.ACTIVE, loaded.status());
    assertEquals(parts, loaded.selectedPartTexts());
  }

  @Test
  void largeGenerationDomainIsCompressedOnDiskAndRestoresExactCanonicalText() {
    PhysicalMap physicalMap = new PhysicalMap();
    PersistentDataStateStore store = new PersistentDataStateStore(physicalMap::asObjectMap);
    EnumMap<GenerationDomain, String> parts =
        StateStoreTestFixtures.standardParts("physical-compressed-domain");
    String largeMarket = "{\"payload\":\"" + repeat('z', 16_000) + "\"}";
    parts.put(GenerationDomain.MARKET, largeMarket);

    SaveAttemptResult result =
        store.save(StateStoreTestFixtures.request("attempt-physical-compressed", parts, null));

    assertEquals(SaveAttemptPhase.CONFIRMED, result.phase());
    Object storedMarket = physicalMap.get(GenerationDomain.MARKET.key(GenerationId.of(1L)));
    assertTrue(storedMarket instanceof String);
    assertTrue(((String) storedMarket).startsWith(PersistentTextCompressionV1.PREFIX));
    assertTrue(((String) storedMarket).length() < largeMarket.length());
    assertFalse(
        physicalMap
            .get(StateStore.ROOT_KEY)
            .toString()
            .startsWith(PersistentTextCompressionV1.PREFIX));
    assertEquals(largeMarket, store.load().selectedPartTexts().get(GenerationDomain.MARKET));
  }

  @Test
  void physicalMapFailureAfterRootRestoresOldRootAndLeavesCandidateInactive() {
    PhysicalMap physicalMap = new PhysicalMap();
    PersistentDataStateStore store = new PersistentDataStateStore(physicalMap::asObjectMap);
    assertEquals(
        SaveAttemptPhase.CONFIRMED,
        store
            .save(
                StateStoreTestFixtures.request(
                    "attempt-before-rollback", StateStoreTestFixtures.standardParts("one"), null))
            .phase());
    String oldRoot = physicalMap.get(StateStore.ROOT_KEY).toString();
    physicalMap.throwAfterRootPut(true);

    SaveAttemptResult failed =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-rollback", StateStoreTestFixtures.standardParts("two"), null));

    assertEquals(SaveAttemptPhase.FAILED_AFTER_ROOT, failed.phase());
    assertTrue(failed.retryAllowed());
    assertEquals("SXB-SAVE-ROOT-WRITE", failed.diagnosticCode().get());
    assertEquals(oldRoot, physicalMap.get(StateStore.ROOT_KEY));
    LoadOutcome loaded = store.load();
    assertEquals(LoadStatus.ACTIVE, loaded.status());
    assertEquals("0000000001", loaded.selectedGeneration().get().generationId().value());
  }

  @Test
  void alternatingPhysicalRootReadbackLatchesWriteOwnershipAndForbidsSecondSave() {
    PhysicalMap physicalMap = new PhysicalMap();
    PersistentDataStateStore store = new PersistentDataStateStore(physicalMap::asObjectMap);
    assertEquals(
        SaveAttemptPhase.CONFIRMED,
        store
            .save(
                StateStoreTestFixtures.request(
                    "attempt-before-lock", StateStoreTestFixtures.standardParts("one"), null))
            .phase());
    physicalMap.alternateRootReadback(true);

    SaveAttemptResult locked =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-physical-lock", StateStoreTestFixtures.standardParts("two"), null));
    int rootAttemptsAfterLock = physicalMap.rootPutAttempts();
    SaveAttemptResult second =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-after-lock", StateStoreTestFixtures.standardParts("three"), null));

    assertEquals(SaveAttemptPhase.WRITE_LOCKED_UNTIL_RELOAD, locked.phase());
    assertTrue(locked.writeBarrierHeld());
    assertFalse(locked.retryAllowed());
    assertEquals(locked, second);
    assertEquals(rootAttemptsAfterLock, physicalMap.rootPutAttempts());
    assertEquals(LoadStatus.READ_ONLY_BLOCKED, store.load().status());
  }

  @Test
  void nonStringSxbValueLatchesReadOnlyWithoutCoercionOrForeignMutation() {
    PhysicalMap physicalMap = new PhysicalMap();
    Object foreignValue = new Object();
    Object unsupported = new Object();
    physicalMap.put("other_mod.state", foreignValue);
    physicalMap.put("sector_bourse.unsupported", unsupported);
    PersistentDataStateStore store = new PersistentDataStateStore(physicalMap::asObjectMap);

    assertEquals(LoadStatus.READ_ONLY_BLOCKED, store.load().status());
    physicalMap.remove("sector_bourse.unsupported");
    LoadOutcome stillBlocked = store.load();
    SaveAttemptResult save =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-schema-block", StateStoreTestFixtures.standardParts("blocked"), null));

    assertEquals(LoadStatus.READ_ONLY_BLOCKED, stillBlocked.status());
    assertEquals(PersistentDataStateStore.SCHEMA_DIAGNOSTIC, stillBlocked.diagnosticCode().get());
    assertEquals(SaveAttemptPhase.SAVE_SKIPPED_READ_ONLY, save.phase());
    assertEquals(PersistentDataStateStore.SCHEMA_DIAGNOSTIC, save.diagnosticCode().get());
    assertSame(foreignValue, physicalMap.get("other_mod.state"));
    assertFalse(physicalMap.containsKey(StateStore.ROOT_KEY));
  }

  @Test
  void replacedPhysicalMapLatchesIdentityWithoutWritingEitherMap() {
    PhysicalMap first = new PhysicalMap();
    PhysicalMap replacement = new PhysicalMap();
    AtomicReference<Map<String, Object>> current =
        new AtomicReference<Map<String, Object>>(first.asObjectMap());
    PersistentDataStateStore store = new PersistentDataStateStore(() -> current.get());

    assertEquals(LoadStatus.NEW, store.load().status());
    current.set(replacement.asObjectMap());
    LoadOutcome replaced = store.load();
    current.set(first.asObjectMap());
    LoadOutcome restored = store.load();

    assertEquals(LoadStatus.READ_ONLY_BLOCKED, replaced.status());
    assertEquals(PersistentDataStateStore.MAP_IDENTITY_DIAGNOSTIC, replaced.diagnosticCode().get());
    assertEquals(LoadStatus.READ_ONLY_BLOCKED, restored.status());
    assertEquals(PersistentDataStateStore.MAP_IDENTITY_DIAGNOSTIC, restored.diagnosticCode().get());
    assertTrue(first.asObjectMap().isEmpty());
    assertTrue(replacement.asObjectMap().isEmpty());
  }

  @Test
  void sourceAccessFailureLatchesWithoutWritingTheBoundMap() {
    PhysicalMap physicalMap = new PhysicalMap();
    AtomicBoolean failAccess = new AtomicBoolean(false);
    PersistentDataStateStore store =
        new PersistentDataStateStore(
            () -> {
              if (failAccess.get()) {
                throw new IllegalStateException("injected physical-map access failure");
              }
              return physicalMap.asObjectMap();
            });

    assertEquals(LoadStatus.NEW, store.load().status());
    failAccess.set(true);
    LoadOutcome failed = store.load();
    failAccess.set(false);
    LoadOutcome restored = store.load();

    assertEquals(LoadStatus.READ_ONLY_BLOCKED, failed.status());
    assertEquals(PersistentDataStateStore.MAP_ACCESS_DIAGNOSTIC, failed.diagnosticCode().get());
    assertEquals(LoadStatus.READ_ONLY_BLOCKED, restored.status());
    assertEquals(PersistentDataStateStore.MAP_ACCESS_DIAGNOSTIC, restored.diagnosticCode().get());
    assertTrue(physicalMap.asObjectMap().isEmpty());
  }

  @Test
  void successfulPhysicalSavesPreserveForeignAndLegacyObjectReferences() {
    PhysicalMap physicalMap = new PhysicalMap();
    Object foreignValue = new Object();
    Object legacyValue = new Object();
    Map<String, Object> foreignMap = new LinkedHashMap<String, Object>();
    List<Object> foreignList = new ArrayList<Object>();
    byte[] foreignBytes = new byte[] {1, 2, 3};
    physicalMap.put("other_mod.runtimeObject", foreignValue);
    physicalMap.put("other_mod.runtimeMap", foreignMap);
    physicalMap.put("other_mod.runtimeList", foreignList);
    physicalMap.put("other_mod.runtimeBytes", foreignBytes);
    PersistentDataStateStore store = new PersistentDataStateStore(physicalMap::asObjectMap);

    assertEquals(
        SaveAttemptPhase.CONFIRMED,
        store
            .save(
                StateStoreTestFixtures.request(
                    "attempt-preserve-one", StateStoreTestFixtures.standardParts("one"), null))
            .phase());
    physicalMap.put(StateStore.LEGACY_STATE_KEY, legacyValue);
    assertEquals(
        SaveAttemptPhase.CONFIRMED,
        store
            .save(
                StateStoreTestFixtures.request(
                    "attempt-preserve-two", StateStoreTestFixtures.standardParts("two"), null))
            .phase());

    assertSame(foreignValue, physicalMap.get("other_mod.runtimeObject"));
    assertSame(foreignMap, physicalMap.get("other_mod.runtimeMap"));
    assertSame(foreignList, physicalMap.get("other_mod.runtimeList"));
    assertSame(foreignBytes, physicalMap.get("other_mod.runtimeBytes"));
    assertSame(legacyValue, physicalMap.get(StateStore.LEGACY_STATE_KEY));
    assertEquals(LoadStatus.ACTIVE, store.load().status());
  }

  @Test
  void offOwnerThreadCallIsRejectedBeforePhysicalMapMutation() throws Exception {
    PhysicalMap physicalMap = new PhysicalMap();
    PersistentDataStateStore store = new PersistentDataStateStore(physicalMap::asObjectMap);
    AtomicReference<RuntimeException> thrown = new AtomicReference<RuntimeException>();
    Thread caller =
        new Thread(
            () -> {
              try {
                store.load();
              } catch (RuntimeException exception) {
                thrown.set(exception);
              }
            },
            "physical-map-non-owner");

    caller.start();
    caller.join(5000L);

    assertFalse(caller.isAlive());
    assertTrue(thrown.get() instanceof IllegalStateException);
    assertFalse(physicalMap.containsKey(StateStore.ROOT_KEY));
  }

  private static String repeat(char value, int count) {
    StringBuilder result = new StringBuilder(count);
    for (int index = 0; index < count; index++) {
      result.append(value);
    }
    return result.toString();
  }

  /** 可注入确定性物理 write/read 故障的可变 Object 值 map。 */
  private static final class PhysicalMap extends AbstractMap<String, Object> {
    /** 精确底层物理 map。 */
    private final Map<String, Object> delegate = new LinkedHashMap<String, Object>();

    /** 按顺序记录的物理写入尝试。 */
    private final List<String> putKeys = new ArrayList<String>();

    /** 下一次 root 写入是否先修改再抛异常。 */
    private boolean throwAfterRootPut;

    /** root 验证是否在 candidate 与旧值间交替。 */
    private boolean alternateRootReadback;

    /** 最近一次 root 写入开始时捕获的旧 root。 */
    private Object oldRootBeforeWrite;

    /** root 写入尝试次数。 */
    private int rootPutAttempts;

    /** 故障协议剩余的可交替 root 读取次数。 */
    private int alternateReadsRemaining;

    /** 启用或禁用一次 root 先修改后抛错故障。 */
    void throwAfterRootPut(boolean enabled) {
      throwAfterRootPut = enabled;
    }

    /** 启用或禁用下一次 root 写入后的交替 root 回读。 */
    void alternateRootReadback(boolean enabled) {
      alternateRootReadback = enabled;
    }

    /** 返回按顺序记录的物理写入尝试。 */
    List<String> putKeys() {
      return Collections.unmodifiableList(new ArrayList<String>(putKeys));
    }

    /** 返回 root 写入尝试次数。 */
    int rootPutAttempts() {
      return rootPutAttempts;
    }

    /** 返回精确 Object 值物理绑定。 */
    Map<String, Object> asObjectMap() {
      return this;
    }

    @Override
    public Object put(String key, Object value) {
      putKeys.add(key);
      if (StateStore.ROOT_KEY.equals(key)) {
        rootPutAttempts++;
        oldRootBeforeWrite = delegate.get(StateStore.ROOT_KEY);
        if (alternateRootReadback) {
          alternateReadsRemaining = 2;
        }
      }
      Object previous = delegate.put(key, value);
      if (StateStore.ROOT_KEY.equals(key) && throwAfterRootPut) {
        throwAfterRootPut = false;
        throw new IllegalStateException("injected physical-map failure after root write");
      }
      return previous;
    }

    @Override
    public Object get(Object key) {
      if (StateStore.ROOT_KEY.equals(key) && alternateReadsRemaining > 0) {
        int read = 3 - alternateReadsRemaining;
        alternateReadsRemaining--;
        if (read == 2) {
          return oldRootBeforeWrite;
        }
      }
      return delegate.get(key);
    }

    @Override
    public boolean containsKey(Object key) {
      return delegate.containsKey(key);
    }

    @Override
    public Object remove(Object key) {
      return delegate.remove(key);
    }

    @Override
    public Set<Entry<String, Object>> entrySet() {
      return delegate.entrySet();
    }
  }
}
