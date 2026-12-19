/*
 * 职责：编译并运行只读 Save API 探针，验证公开游戏回调可链接且不写持久数据。
 * 线程：只能在战役主线程调用；返回的浅拷贝仍可能引用游戏对象，不可修改或跨线程保留。
 * 边界：本源码集被排除在发布 JAR 和 Java 8 核心之外，探针通过不代表真实多键 Save 已具备原子性。
 */
package org.sectorbourse.adapters.starsector.saveprobe;

import com.fs.starfarer.api.BaseModPlugin;
import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 针对公开 Starsector Save API 的编译期和只读运行探针。
 *
 * <p>类继承 {@link BaseModPlugin}，用于证明游戏回调 API 可链接，但该源码集从不注册到发布 Mod。它被排除在 Java 8 核心类路径和发布 JAR 之外。
 *
 * <p>线程：调用方必须在游戏主线程执行探针。类不进行文件 I/O、从不写持久数据，只验证 API 链接和字节码隔离。
 */
public final class SaveApiReadOnlyProbe extends BaseModPlugin {
  /** 创建探针实例，不注册回调，也不触发副作用。 */
  public SaveApiReadOnlyProbe() {}

  /**
   * 复制游戏 persistent-data map，供只读检查。
   *
   * <p>返回不可修改的浅拷贝；值仍可能引用活动游戏对象，调用方不得修改，也不得在当前主线程探针 结束后继续保留。
   *
   * @param sector 要检查 persistent-data map 的战役星区
   * @return 保持插入顺序、不可修改的 persistent-data 条目快照
   * @throws NullPointerException {@code sector} 为 {@code null} 时抛出
   */
  public Map<String, Object> snapshotPersistentData(SectorAPI sector) {
    Objects.requireNonNull(sector, "sector");
    Map<String, Object> persistentData = sector.getPersistentData();
    Objects.requireNonNull(persistentData, "persistentData");
    return Collections.unmodifiableMap(new LinkedHashMap<String, Object>(persistentData));
  }
}
