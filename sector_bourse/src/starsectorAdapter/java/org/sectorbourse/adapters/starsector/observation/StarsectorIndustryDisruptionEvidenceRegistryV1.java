/*
 * 职责：管理可在运行时存在期间注册的结构化停产成本提供者，并采集每个来源的原始读取结果。
 * 边界：不保存游戏对象引用，不修改工业或存档；注册须成对释放；冲突合并策略由 Rust ABI138 决定。
 * 失败语义：重复来源和非法标识在注册时拒绝；提供者异常或空结果只记录为不可用来源。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.campaign.econ.Industry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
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
   * 读取全部已注册提供者对一个工业的原始结果，不在此处决定字段合并。
   *
   * @param industry 当前工业实例
   * @return 按注册顺序冻结的来源结果；提供者异常或空返回记为不可用来源
   */
  public static List<SourceCandidateV1> resolve(Industry industry) {
    if (PROVIDERS.isEmpty()) {
      return Collections.emptyList();
    }
    List<SourceCandidateV1> result = new ArrayList<SourceCandidateV1>(PROVIDERS.size());
    for (RegistrationV1 registration : PROVIDERS) {
      try {
        StarsectorIndustryDisruptionEvidenceV1 observed = registration.provider.read(industry);
        result.add(
            observed == null
                ? SourceCandidateV1.unavailable(registration.sourceId)
                : SourceCandidateV1.value(registration.sourceId, observed));
      } catch (RuntimeException | LinkageError failure) {
        result.add(SourceCandidateV1.unavailable(registration.sourceId));
      }
    }
    return Collections.unmodifiableList(result);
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

  /** 单个已注册提供者读取出的原始证据结果。 */
  public static final class SourceCandidateV1 {
    private final String sourceId;
    private final boolean available;
    private final StarsectorIndustryDisruptionEvidenceV1 evidence;

    private SourceCandidateV1(
        String sourceId, boolean available, StarsectorIndustryDisruptionEvidenceV1 evidence) {
      this.sourceId = Objects.requireNonNull(sourceId, "sourceId");
      this.available = available;
      this.evidence = Objects.requireNonNull(evidence, "evidence");
    }

    static SourceCandidateV1 value(
        String sourceId, StarsectorIndustryDisruptionEvidenceV1 evidence) {
      return new SourceCandidateV1(sourceId, true, Objects.requireNonNull(evidence, "evidence"));
    }

    static SourceCandidateV1 unavailable(String sourceId) {
      return new SourceCandidateV1(sourceId, false, StarsectorIndustryDisruptionEvidenceV1.empty());
    }

    /** 返回注册时使用的稳定来源标识。 */
    public String sourceId() {
      return sourceId;
    }

    /** 返回提供者是否返回了非空值。 */
    public boolean available() {
      return available;
    }

    /** 返回提供者原始证据；不可用来源返回全空证据。 */
    public StarsectorIndustryDisruptionEvidenceV1 evidence() {
      return evidence;
    }
  }
}
