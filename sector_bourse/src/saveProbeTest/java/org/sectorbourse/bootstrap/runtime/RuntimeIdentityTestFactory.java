/*
 * 职责：为适配层集成测试构造包内可见的稳定 runtime 身份。
 * 边界：仅存在于 saveProbeTest source set，不进入生产制品。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import org.sectorbourse.contracts.persistence.GenerationId;

/** 测试专用 runtime 身份工厂。 */
public final class RuntimeIdentityTestFactory {
  private RuntimeIdentityTestFactory() {}

  /** 创建一个确定性的完整 runtime 身份。 */
  public static SessionRuntimeIdentityV1 create(GenerationId generation, String hash) {
    Map<SessionRuntimeComponentV1, String> components =
        new EnumMap<SessionRuntimeComponentV1, String>(SessionRuntimeComponentV1.class);
    for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
      components.put(component, "component-" + component.name().toLowerCase(Locale.ROOT));
    }
    return new SessionRuntimeIdentityV1("runtime", generation, components, hash);
  }
}
