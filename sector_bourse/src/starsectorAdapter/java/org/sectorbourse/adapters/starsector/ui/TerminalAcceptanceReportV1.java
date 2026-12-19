/*
 * 职责：承载一次完整验收运行的分类检查、证据、手工项和 JSON 报告写入。
 * 输入/输出：测试名称、状态和短证据输入；输出不可变检查列表及 common 诊断文件。
 * 边界：不执行交易、不读取隐藏业务状态，也不把手工视觉检查误报为通过。
 * 失败语义：报告写入失败只返回空路径，不影响已经完成的只读检查。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 单入口完整验收的可审计报告。 */
public final class TerminalAcceptanceReportV1 {
  /** 稳定报告路径。 */
  public static final String PATH = "sector_bourse/diagnostics/latest-acceptance.json";

  /** 不支持子目录时的回退路径。 */
  public static final String FALLBACK_PATH = "sector_bourse/latest-acceptance.json";

  private final String sessionId;
  private final long startedAtMillis;
  private final List<CheckV1> checks = new ArrayList<CheckV1>();
  private StarsectorTerminalAcceptanceReportProjectionV1.ReportProjectionV1 cachedProjection;

  /** 创建一次报告。 */
  public TerminalAcceptanceReportV1(String sessionId) {
    this.sessionId = requireText(sessionId, "sessionId");
    this.startedAtMillis = System.currentTimeMillis();
  }

  /** 添加一个检查。 */
  public void add(String category, String name, CheckStatusV1 status, String evidence) {
    checks.add(
        StarsectorTerminalAcceptanceReportProjectionV1.INSTANCE.normalize(
            category, name, status, evidence));
    cachedProjection = null;
  }

  /** 返回不可变检查列表。 */
  public List<CheckV1> checks() {
    return Collections.unmodifiableList(checks);
  }

  /** 返回是否包含自动失败项。 */
  public boolean hasAutomatedFailure() {
    return projection(false).hasAutomatedFailure();
  }

  /** 返回指定状态的计数。 */
  public int count(CheckStatusV1 status) {
    return projection(false).count(status);
  }

  /** 返回适合终端反馈的一行摘要。 */
  public String summary() {
    return projection(false).summary();
  }

  /** 写入 common 诊断目录；成功时返回实际路径。 */
  public java.util.Optional<String> write() {
    try {
      String text = projection(true).reportJson();
      try {
        Global.getSettings().writeTextFileToCommon(PATH, text);
        return java.util.Optional.of(PATH);
      } catch (IOException firstFailure) {
        Global.getSettings().writeTextFileToCommon(FALLBACK_PATH, text);
        return java.util.Optional.of(FALLBACK_PATH);
      }
    } catch (IOException | RuntimeException | LinkageError failure) {
      return java.util.Optional.empty();
    }
  }

  private StarsectorTerminalAcceptanceReportProjectionV1.ReportProjectionV1 projection(
      boolean refresh) {
    if (!refresh && cachedProjection != null) {
      return cachedProjection;
    }
    StarsectorTerminalAcceptanceReportProjectionV1.ReportProjectionV1 projected =
        StarsectorTerminalAcceptanceReportProjectionV1.INSTANCE.project(
            sessionId,
            Instant.ofEpochMilli(startedAtMillis).toString(),
            Instant.now().toString(),
            Collections.unmodifiableList(new ArrayList<CheckV1>(checks)));
    cachedProjection = projected;
    return projected;
  }

  private static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    String trimmed = value.trim();
    if (trimmed.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return trimmed;
  }

  /** 检查状态。 */
  public enum CheckStatusV1 {
    PASS,
    FAIL,
    INFO,
    MANUAL
  }

  /** 不可变检查项。 */
  public static final class CheckV1 {
    private final String category;
    private final String name;
    private final CheckStatusV1 status;
    private final String evidence;
    private final String compactText;

    CheckV1(
        String category, String name, CheckStatusV1 status, String evidence, String compactText) {
      this.category = category;
      this.name = name;
      this.status = status;
      this.evidence = evidence;
      this.compactText = compactText;
    }

    public String category() {
      return category;
    }

    public String name() {
      return name;
    }

    public CheckStatusV1 status() {
      return status;
    }

    public String evidence() {
      return evidence;
    }

    /** 返回紧凑日志文本。 */
    public String compactText() {
      return compactText;
    }
  }
}
