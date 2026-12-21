// 不可变清单条目，描述一条确切持久化 String：规范 generation-domain 键、UTF-8 SHA-256、UTF-16 代码单元数与 UTF-8 字节数。
// 构造时校验键必须形如 sector_bourse.gen.<generationId>.<已知域后缀>，哈希须带 sha256: 前缀且为 64 位小写十六进制，度量非负。
// 键不满足规范格式或域未知时抛出 IllegalArgumentException，校验失败即拒绝创建，不做任何静默修正。

package org.sectorbourse.contracts.persistence;

import java.util.Objects;

/**
 * 针对一条确切持久化 Java String 的不可变清单条目。
 *
 * <p>规范键必须命名一个 generation-domain 部分。这三项度量描述 任何 JSON 解析之前的确切源字符串：UTF-8 字节的 SHA-256、Java UTF-16
 * 代码单元数， 以及编码后的 UTF-8 字节数。
 */
public final class PartDescriptor {
  /** 规范的物理存储键。 */
  private final String key;

  /** 确切 Java String 的 UTF-8 字节哈希。 */
  private final String sha256Utf8;

  /** Java String 的 UTF-16 代码单元数量。 */
  private final long javaChars;

  /** UTF-8 编码字节数量。 */
  private final long utf8Bytes;

  /** 所属域是否为必需域。 */
  private final boolean required;

  /**
   * 创建一个经过校验的部分描述符。
   *
   * @param key 规范的 generation-domain 键
   * @param sha256Utf8 带前缀的确切 String UTF-8 SHA-256
   * @param javaChars 非负的 Java UTF-16 代码单元数
   * @param utf8Bytes 非负的 UTF-8 字节数
   * @param required 必需域标志
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果键、哈希或度量无效
   */
  public PartDescriptor(
      String key, String sha256Utf8, long javaChars, long utf8Bytes, boolean required) {
    this.key = requireGenerationPartKey(key);
    this.sha256Utf8 = PersistenceContractText.requireSha256(sha256Utf8, "sha256Utf8");
    if (javaChars < 0L || utf8Bytes < 0L) {
      throw new IllegalArgumentException("part measurements must be non-negative");
    }
    this.javaChars = javaChars;
    this.utf8Bytes = utf8Bytes;
    this.required = required;
  }

  /**
   * 返回规范的物理键。
   *
   * @return generation-domain 键
   */
  public String key() {
    return key;
  }

  /**
   * 返回确切的 String UTF-8 哈希。
   *
   * @return 带前缀的 SHA-256 值
   */
  public String sha256Utf8() {
    return sha256Utf8;
  }

  /**
   * 返回 Java UTF-16 代码单元数。
   *
   * @return 非负的字符数
   */
  public long javaChars() {
    return javaChars;
  }

  /**
   * 返回 UTF-8 字节数。
   *
   * @return 非负的字节数
   */
  public long utf8Bytes() {
    return utf8Bytes;
  }

  /**
   * 返回清单必需标志。
   *
   * @return 对于必需域为 {@code true}
   */
  public boolean required() {
    return required;
  }

  /**
   * 比较所有描述符字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof PartDescriptor)) {
      return false;
    }
    PartDescriptor that = (PartDescriptor) other;
    return javaChars == that.javaChars
        && utf8Bytes == that.utf8Bytes
        && required == that.required
        && key.equals(that.key)
        && sha256Utf8.equals(that.sha256Utf8);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(key, sha256Utf8, javaChars, utf8Bytes, required);
  }

  private static String requireGenerationPartKey(String key) {
    Objects.requireNonNull(key, "key");
    String prefix = "sector_bourse.gen.";
    if (!key.startsWith(prefix)) {
      throw new IllegalArgumentException("part key must be a canonical generation key");
    }
    int domainSeparator = key.lastIndexOf('.');
    if (domainSeparator <= prefix.length()) {
      throw new IllegalArgumentException("part key must include generation and domain");
    }
    String generationText = key.substring(prefix.length(), domainSeparator);
    String domain = key.substring(domainSeparator + 1);
    GenerationId generationId = new GenerationId(generationText);
    boolean knownDomain = false;
    for (GenerationDomain candidate : GenerationDomain.values()) {
      if (candidate.keySuffix().equals(domain)) {
        knownDomain = true;
        break;
      }
    }
    if (!knownDomain || !key.equals(domainKey(generationId, domain))) {
      throw new IllegalArgumentException("part key is not canonical");
    }
    return key;
  }

  private static String domainKey(GenerationId generationId, String domain) {
    for (GenerationDomain candidate : GenerationDomain.values()) {
      if (candidate.keySuffix().equals(domain)) {
        return candidate.key(generationId);
      }
    }
    throw new IllegalArgumentException("unknown generation domain");
  }
}
