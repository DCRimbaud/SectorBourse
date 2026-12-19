/*
 * 职责：管理可在运行时存在期间注册的结构化停产成本提供者，并合并同一工业的只读证据。
 * 边界：不保存游戏对象引用，不修改工业或存档；注册须成对释放。
 * 失败语义：重复来源、非法标识、提供者异常或同字段值冲突均不发布冲突数值。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.campaign.econ.Industry;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/** 进程内结构化停产成本提供者注册表。 */
public final class StarsectorIndustryDisruptionEvidenceRegistryV1 {
  private static final CopyOnWriteArrayList<RegistrationV1> PROVIDERS =
      new CopyOnWriteArrayList<RegistrationV1>();

  private StarsectorIndustryDisruptionEvidenceRegistryV1() {}

  /**
   * 注册一个具名只读提供者；调用方必须在卸载或关闭时释放返回句柄。
   *
   * @param sourceId 稳定的提供者标识
   * @param provider 只读证据提供者
   * @return 可重复关闭的注销句柄
   */
  public static RegistrationV1 register(
      String sourceId, StarsectorIndustryDisruptionEvidenceProviderV1 provider) {
    String checked = requireSourceId(sourceId);
    Objects.requireNonNull(provider, "provider");
    for (RegistrationV1 existing : PROVIDERS) {
      if (existing.sourceId.equals(checked)) {
        throw new IllegalStateException(
            "industry disruption evidence provider already registered: " + checked);
      }
    }
    RegistrationV1 registration = new RegistrationV1(checked, provider);
    PROVIDERS.add(registration);
    return registration;
  }

  /**
   * 合并全部已注册提供者对一个工业的显式证据。
   *
   * <p>相同值重复出现保持幂等；任一同字段冲突或提供者抛错时该字段保持缺失。
   *
   * @param industry 当前工业实例
   * @return 无冲突的结构化证据
   */
  public static StarsectorIndustryDisruptionEvidenceV1 resolve(Industry industry) {
    // 提供者可以只读取外部结构来源；若其实现需要当前实例会自行校验，异常时按缺失处理。
    OptionalLong permanentDamage = OptionalLong.empty();
    OptionalLong restartCost = OptionalLong.empty();
    boolean[] permanentConflict = {false};
    boolean[] restartConflict = {false};
    for (RegistrationV1 registration : PROVIDERS) {
      StarsectorIndustryDisruptionEvidenceV1 observed;
      try {
        observed = registration.provider.read(industry);
      } catch (RuntimeException | LinkageError failure) {
        return StarsectorIndustryDisruptionEvidenceV1.empty();
      }
      if (observed == null) {
        return StarsectorIndustryDisruptionEvidenceV1.empty();
      }
      permanentDamage =
          merge(permanentDamage, observed.permanentDamageMinorUnits(), permanentConflict);
      restartCost = merge(restartCost, observed.restartCostMinorUnits(), restartConflict);
    }
    return StarsectorIndustryDisruptionEvidenceV1.of(
        permanentConflict[0] ? OptionalLong.empty() : permanentDamage,
        restartConflict[0] ? OptionalLong.empty() : restartCost);
  }

  private static OptionalLong merge(
      OptionalLong current, OptionalLong incoming, boolean[] conflict) {
    if (!incoming.isPresent()) {
      return current;
    }
    if (!current.isPresent()) {
      return incoming;
    }
    if (current.getAsLong() != incoming.getAsLong()) {
      conflict[0] = true;
    }
    return current;
  }

  private static String requireSourceId(String sourceId) {
    String checked = Objects.requireNonNull(sourceId, "sourceId");
    if (checked.isEmpty() || checked.length() > 128) {
      throw new IllegalArgumentException("sourceId must contain 1 to 128 characters");
    }
    for (int index = 0; index < checked.length(); index++) {
      char character = checked.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException("sourceId must be visible ASCII without spaces");
      }
    }
    return checked;
  }

  /** 可重复关闭的提供者注册句柄。 */
  public static final class RegistrationV1 implements AutoCloseable {
    private final String sourceId;
    private final StarsectorIndustryDisruptionEvidenceProviderV1 provider;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private RegistrationV1(
        String sourceId, StarsectorIndustryDisruptionEvidenceProviderV1 provider) {
      this.sourceId = sourceId;
      this.provider = provider;
    }

    public String sourceId() {
      return sourceId;
    }

    @Override
    public void close() {
      if (closed.compareAndSet(false, true)) {
        PROVIDERS.remove(this);
      }
    }
  }
}
