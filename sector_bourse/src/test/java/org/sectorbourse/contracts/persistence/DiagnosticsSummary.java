// 不可变类 DiagnosticsSummary 封装嵌入规范根信封的诊断报告摘要（扩展版本、报告标识、报告哈希与游戏日）。
// 不变量：extensionVersion 为正、gameDay 非负，reportSha256 须为带前缀的 SHA-256，否则构造失败。

package org.sectorbourse.contracts.persistence;

import java.util.Objects;

/** 嵌入在规范根信封中的不可变诊断报告封印。 */
public final class DiagnosticsSummary {
  /** 诊断扩展模式版本。 */
  private final int extensionVersion;

  /** 稳定的报告标识。 */
  private final String reportId;

  /** 精确报告证据的哈希。 */
  private final String reportSha256;

  /** 报告所覆盖的游戏日。 */
  private final long gameDay;

  /**
   * 创建一个经过校验的诊断摘要。
   *
   * @param extensionVersion 正的扩展版本
   * @param reportId 可见 ASCII 的报告标识
   * @param reportSha256 带前缀的 SHA-256 报告哈希
   * @param gameDay 非负游戏日
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果版本、标识、哈希或游戏日无效
   */
  public DiagnosticsSummary(
      int extensionVersion, String reportId, String reportSha256, long gameDay) {
    if (extensionVersion < 1) {
      throw new IllegalArgumentException("extensionVersion must be positive");
    }
    this.extensionVersion = extensionVersion;
    this.reportId = PersistenceContractText.requireIdentifier(reportId, "reportId");
    this.reportSha256 = PersistenceContractText.requireSha256(reportSha256, "reportSha256");
    if (gameDay < 0L) {
      throw new IllegalArgumentException("gameDay must be non-negative");
    }
    this.gameDay = gameDay;
  }

  /**
   * 返回诊断扩展版本。
   *
   * @return 正的版本
   */
  public int extensionVersion() {
    return extensionVersion;
  }

  /**
   * 返回报告标识。
   *
   * @return 可见 ASCII 的报告 id
   */
  public String reportId() {
    return reportId;
  }

  /**
   * 返回精确的报告哈希。
   *
   * @return 带前缀的 SHA-256
   */
  public String reportSha256() {
    return reportSha256;
  }

  /**
   * 返回所覆盖的游戏日。
   *
   * @return 非负游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 比较所有摘要字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof DiagnosticsSummary)) {
      return false;
    }
    DiagnosticsSummary that = (DiagnosticsSummary) other;
    return extensionVersion == that.extensionVersion
        && gameDay == that.gameDay
        && reportId.equals(that.reportId)
        && reportSha256.equals(that.reportSha256);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(extensionVersion, reportId, reportSha256, gameDay);
  }
}
