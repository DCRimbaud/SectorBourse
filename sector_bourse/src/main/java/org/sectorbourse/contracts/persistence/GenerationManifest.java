// 嵌入活动与上一个根对象的不可变 generation manifest，含 generation、保存尝试 id、manifest 哈希与域 descriptor 映射。
// 构造时强制：必需域必须存在、history 可选、descriptor 键须与 generation+domain 匹配、required 标志须符合域规则。
// manifest 哈希由规范编码器提供，仅可通过 withManifestSha256 重新绑定生成新实例。

package org.sectorbourse.contracts.persistence;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * 嵌入在活动与上一个根对象内部的不可变 generation manifest。
 *
 * <p>每个必需域必须存在，history 为可选，descriptor 键必须与 generation 匹配，且每个 descriptor 的 required
 * 标志必须符合其域规则。manifest 哈希由 规范编码器提供，只能通过创建另一个不可变值来重新绑定。
 */
public final class GenerationManifest {
  /** 固定宽度的 generation 标识。 */
  private final GenerationId generationId;

  /** 产生此 generation 的保存尝试。 */
  private final String saveAttemptId;

  /** parts 映射的规范哈希。 */
  private final String manifestSha256;

  /** 按稳定枚举顺序排列的不可变域 descriptor。 */
  private final Map<GenerationDomain, PartDescriptor> parts;

  /**
   * 创建一个经过校验的 generation manifest。
   *
   * @param generationId 固定宽度的 generation 标识
   * @param saveAttemptId 可见 ASCII 的保存尝试标识
   * @param manifestSha256 带前缀的规范 manifest SHA-256
   * @param parts 域 descriptor
   * @throws NullPointerException 如果必需参数或 descriptor 为 {@code null}
   * @throws IllegalArgumentException 如果必需域、键、标志或度量无效
   */
  public GenerationManifest(
      GenerationId generationId,
      String saveAttemptId,
      String manifestSha256,
      Map<GenerationDomain, PartDescriptor> parts) {
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.saveAttemptId = PersistenceContractText.requireIdentifier(saveAttemptId, "saveAttemptId");
    this.manifestSha256 = PersistenceContractText.requireSha256(manifestSha256, "manifestSha256");
    Objects.requireNonNull(parts, "parts");
    EnumMap<GenerationDomain, PartDescriptor> copied =
        new EnumMap<GenerationDomain, PartDescriptor>(GenerationDomain.class);
    for (Map.Entry<GenerationDomain, PartDescriptor> entry : parts.entrySet()) {
      GenerationDomain domain = Objects.requireNonNull(entry.getKey(), "domain");
      PartDescriptor descriptor = Objects.requireNonNull(entry.getValue(), "part");
      if (descriptor.required() != domain.isRequired()) {
        throw new IllegalArgumentException("part required flag differs from domain rule");
      }
      if (!descriptor.key().equals(domain.key(generationId))) {
        throw new IllegalArgumentException("part key does not match generation and domain");
      }
      copied.put(domain, descriptor);
    }
    for (GenerationDomain domain : GenerationDomain.values()) {
      if (domain.isRequired() && !copied.containsKey(domain)) {
        throw new IllegalArgumentException("required domain is missing: " + domain.keySuffix());
      }
    }
    this.parts = Collections.unmodifiableMap(copied);
  }

  /**
   * 返回 generation 标识。
   *
   * @return 固定宽度的 generation
   */
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 返回产生此 generation 的保存尝试。
   *
   * @return 可见 ASCII 的保存尝试标识
   */
  public String saveAttemptId() {
    return saveAttemptId;
  }

  /**
   * 返回规范 manifest 哈希。
   *
   * @return 带前缀的 SHA-256 值
   */
  public String manifestSha256() {
    return manifestSha256;
  }

  /**
   * 返回所有域 descriptor。
   *
   * @return 按枚举顺序排列的不可修改映射
   */
  public Map<GenerationDomain, PartDescriptor> parts() {
    return parts;
  }

  /**
   * 返回一个可选的域 descriptor。
   *
   * @param domain 要查询的域
   * @return 存在时的 descriptor
   * @throws NullPointerException 如果 {@code domain} 为 {@code null}
   */
  public PartDescriptor part(GenerationDomain domain) {
    Objects.requireNonNull(domain, "domain");
    return parts.get(domain);
  }

  /**
   * 返回带有新规范 manifest 哈希的副本。
   *
   * @param newManifestSha256 规范 manifest 哈希
   * @return 重新绑定后的不可变 manifest
   * @throws NullPointerException 如果 {@code newManifestSha256} 为 {@code null}
   * @throws IllegalArgumentException 如果哈希不是规范的
   */
  public GenerationManifest withManifestSha256(String newManifestSha256) {
    return new GenerationManifest(generationId, saveAttemptId, newManifestSha256, parts);
  }

  /**
   * 比较所有 manifest 字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof GenerationManifest)) {
      return false;
    }
    GenerationManifest that = (GenerationManifest) other;
    return generationId.equals(that.generationId)
        && saveAttemptId.equals(that.saveAttemptId)
        && manifestSha256.equals(that.manifestSha256)
        && parts.equals(that.parts);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(generationId, saveAttemptId, manifestSha256, parts);
  }
}
