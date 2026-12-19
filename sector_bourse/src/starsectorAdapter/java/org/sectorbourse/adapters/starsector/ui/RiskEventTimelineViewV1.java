/*
 * 职责：承载 Rust ABI77 已筛选、分级、排序和截断后的只读风险时间线 DTO。
 * 边界：只保存不可变事件字段，不执行排序、严重度映射或时间线窗口计算。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 风险/市场/订单事件时间线只读视图。 */
final class RiskEventTimelineViewV1 {
  private final List<EventV1> events;

  RiskEventTimelineViewV1(List<EventV1> events) {
    this.events = Collections.unmodifiableList(new ArrayList<EventV1>(events));
  }

  List<EventV1> events() {
    return events;
  }

  boolean isEmpty() {
    return events.isEmpty();
  }

  /** 时间线事件类别。 */
  enum EventKindV1 {
    RISK,
    MARKET,
    ORDER
  }

  /** UI 事件严重度。 */
  enum SeverityV1 {
    INFO,
    WARNING,
    CRITICAL
  }

  /** 单条不可变时间线事件。 */
  static final class EventV1 {
    private final long tick;
    private final long sequence;
    private final EventKindV1 kind;
    private final SeverityV1 severity;
    private final String code;
    private final String detail;

    EventV1(
        long tick,
        long sequence,
        EventKindV1 kind,
        SeverityV1 severity,
        String code,
        String detail) {
      if (tick < 0L || sequence < 0L) {
        throw new IllegalArgumentException("timeline tick and sequence must be non-negative");
      }
      this.tick = tick;
      this.sequence = sequence;
      this.kind = Objects.requireNonNull(kind, "kind");
      this.severity = Objects.requireNonNull(severity, "severity");
      this.code = requireText(code, "code");
      this.detail = requireText(detail, "detail");
    }

    long tick() {
      return tick;
    }

    long sequence() {
      return sequence;
    }

    EventKindV1 kind() {
      return kind;
    }

    SeverityV1 severity() {
      return severity;
    }

    String code() {
      return code;
    }

    String detail() {
      return detail;
    }

    private static String requireText(String value, String label) {
      Objects.requireNonNull(value, label);
      String checked = value.trim();
      if (checked.isEmpty()) {
        throw new IllegalArgumentException(label + " must not be empty");
      }
      return checked;
    }
  }
}
