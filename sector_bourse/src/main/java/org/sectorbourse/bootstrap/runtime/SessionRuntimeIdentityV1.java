/*
 * 职责：绑定 runtime 标识、generation、确定性组件标识和 composition hash。
 * 边界：runtime 标识只要求同时活动实例唯一，不是持久 save token；映射不可变且稳定排序。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 显式构建的核心会话 runtime 的不可变逻辑身份。
 *
 * <p>runtime 标识由调用方持有，并须在所有同时活动 runtime 中唯一。组件标识是该 runtime 标识的 确定性子身份。组合哈希绑定 runtime
 * 身份、generation、策略版本、初始已提交市场状态和组件标识 集合，但不宣称持久 save 身份。
 */
public final class SessionRuntimeIdentityV1 {
  /** 调用方持有的 runtime 身份。 */
  private final String runtimeId;

  /** 当前持久 save generation。 */
  private final GenerationId generationId;

  /** 确定性子组件身份。 */
  private final Map<SessionRuntimeComponentV1, String> componentIds;

  /** 完整组合身份的 canonical 摘要。 */
  private final String compositionHash;

  /** 创建由 runtime builder 持有的已验证身份。 */
  SessionRuntimeIdentityV1(
      String runtimeId,
      GenerationId generationId,
      Map<SessionRuntimeComponentV1, String> componentIds,
      String compositionHash) {
    this.runtimeId = SessionRuntimeText.requireIdentifier(runtimeId, "runtimeId", 128);
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    Objects.requireNonNull(componentIds, "componentIds");
    EnumMap<SessionRuntimeComponentV1, String> copied =
        new EnumMap<SessionRuntimeComponentV1, String>(SessionRuntimeComponentV1.class);
    for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
      String componentId =
          SessionRuntimeText.requireIdentifier(
              componentIds.get(component), "componentId." + component.name(), 192);
      copied.put(component, componentId);
    }
    if (componentIds.size() != SessionRuntimeComponentV1.values().length) {
      throw new IllegalArgumentException("component identity set must be complete");
    }
    this.componentIds = Collections.unmodifiableMap(copied);
    this.compositionHash = SessionRuntimeText.requireSha256(compositionHash, "compositionHash");
  }

  /**
   * 为单个 Rust committed host handle 构造仅保留代际与不透明提交哈希的只读会话身份。
   *
   * <p>Java 只保留 generation 和 opaque committed hash 作为读模型 fence 与诊断标记；所有真实组件身份与组合摘要由 Rust live
   * handle 自身持有。组件标识使用稳定派生值，不参与任何业务计算。
   *
   * @param generationId 当前 committed generation
   * @param committedHash Rust observation 提供的 64 位小写状态哈希
   * @return host 驱动会话的只读身份
   */
  public static SessionRuntimeIdentityV1 committedHost(
      GenerationId generationId, String committedHash) {
    Objects.requireNonNull(generationId, "generationId");
    String runtimeId = "host-" + generationId.value();
    EnumMap<SessionRuntimeComponentV1, String> componentIds =
        new EnumMap<SessionRuntimeComponentV1, String>(SessionRuntimeComponentV1.class);
    for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
      componentIds.put(component, runtimeId + "-" + component.name().toLowerCase(Locale.ROOT));
    }
    return new SessionRuntimeIdentityV1(runtimeId, generationId, componentIds, committedHash);
  }

  /**
   * 返回调用方持有的 runtime 身份。
   *
   * @return 可见 ASCII runtime 标识
   */
  public String runtimeId() {
    return runtimeId;
  }

  /**
   * 返回每个修改组件共同 fence 的存档 generation。
   *
   * @return 十位 generation 身份
   */
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 返回一个逻辑组件的确定性标识。
   *
   * @param component 组件类型
   * @return 稳定子标识
   * @throws NullPointerException {@code component} 为 {@code null} 时抛出
   */
  public String componentId(SessionRuntimeComponentV1 component) {
    return componentIds.get(Objects.requireNonNull(component, "component"));
  }

  /**
   * 返回全部逻辑组件标识。
   *
   * @return 不可变组件 map
   */
  public Map<SessionRuntimeComponentV1, String> componentIds() {
    return componentIds;
  }

  /**
   * 返回组合摘要。
   *
   * @return 小写 SHA-256 摘要
   */
  public String compositionHash() {
    return compositionHash;
  }

  /** 比较全部身份字段。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof SessionRuntimeIdentityV1)) {
      return false;
    }
    SessionRuntimeIdentityV1 that = (SessionRuntimeIdentityV1) other;
    return runtimeId.equals(that.runtimeId)
        && generationId.equals(that.generationId)
        && componentIds.equals(that.componentIds)
        && compositionHash.equals(that.compositionHash);
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希值。 */
  @Override
  public int hashCode() {
    return Objects.hash(runtimeId, generationId, componentIds, compositionHash);
  }
}
