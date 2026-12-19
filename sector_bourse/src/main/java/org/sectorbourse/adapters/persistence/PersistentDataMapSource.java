/*
 * 职责：向 physical StateStore façade 提供当前游戏持有的精确 persistent-data map。
 * 边界：每次调用必须返回同一 owner 线程可见的 map 绑定；不得复制、包装或创建第二状态源。
 */
package org.sectorbourse.adapters.persistence;

import java.util.Map;

/** 提供宿主 API 当前绑定的唯一 physical persistent-data map。 */
@FunctionalInterface
public interface PersistentDataMapSource {
  /**
   * 在不复制、不修改的前提下返回当前 physical map。
   *
   * @return 当前 {@code Map<String,Object>} 绑定
   */
  Map<String, Object> getPersistentData();
}
