/*
 * 职责：解析 Rust 新闻档案在 sourceId 中持久化的 editorial.v1 事件演示键。
 * 输入/输出：稳定存档键字符串输出事件类型、行动阶段、发起势力和模板家族；不读取游戏对象或本地化资源。
 * 边界：只负责格式校验与语义分组，不计算事件身份、压力、排序或虚构缺失字段。
 * 失败语义：旧档案哈希、普通信号来源或格式不合法的键返回空，调用方回退到既有信号类别文案。
 */
package org.sectorbourse.ui;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/** 新闻事件演示键的只读解析结果。 */
public final class CompanyNewsEditorialKeyV1 {
  private static final String PREFIX = "editorial.v1.";

  private final String eventType;
  private final String stage;
  private final String factionId;

  private CompanyNewsEditorialKeyV1(String eventType, String stage, String factionId) {
    this.eventType = eventType;
    this.stage = stage;
    this.factionId = factionId;
  }

  /**
   * 解析 {@code editorial.v1.<eventType>.<stage>.<faction>}。
   *
   * <p>三段 token 在 Rust 写入前已经归一为小写 ASCII 字母、数字、下划线或连字符，因此这里严格
   * 拒绝空段、额外段或其它字符；识别失败不能猜测字段，否则旧档案哈希会被错误解释成事件。
   */
  public static Optional<CompanyNewsEditorialKeyV1> parse(String value) {
    // 只有带固定版本前缀的持久化键属于本格式；普通信号和历史哈希必须失败关闭，不能猜测分类。
    if (value == null || !value.startsWith(PREFIX)) {
      return Optional.empty();
    }
    String remainder = value.substring(PREFIX.length());
    // -1 保留末尾空段；严格三段校验可避免额外点号被 split 静默吞掉后误读字段。
    String[] parts = remainder.split("\\.", -1);
    if (parts.length != 3
        || !validToken(parts[0])
        || !validToken(parts[1])
        || !validToken(parts[2])) {
      return Optional.empty();
    }
    return Optional.of(new CompanyNewsEditorialKeyV1(parts[0], parts[1], parts[2]));
  }

  public String eventType() {
    return eventType;
  }

  public String stage() {
    return stage;
  }

  public String factionId() {
    return factionId;
  }

  /** 返回新闻文案家族；无法归入已知军事行动时回退通用新闻模板。 */
  public String templateFamily() {
    // 用稳定事件类型子串归族，模板选择不依赖本地化文本；未知类型返回空串交由调用方降级。
    String normalized = eventType.toLowerCase(Locale.ROOT);
    if (normalized.contains("takeover") || normalized.contains("capture")) {
      return "takeover";
    }
    if (normalized.contains("blockade")) {
      return "blockade";
    }
    if (normalized.contains("raid")) {
      return "raid";
    }
    if (normalized.contains("punitive")) {
      return "punitive";
    }
    if (normalized.contains("expedition") || normalized.contains("invasion")) {
      return "expedition";
    }
    if (normalized.contains("pirate") || normalized.contains("luddic")) {
      return "hostility";
    }
    if (normalized.contains("hostility") || normalized.contains("war")) {
      return "hostility";
    }
    return "";
  }

  private static boolean validToken(String value) {
    // 长度上限与字符集必须和 Rust 写入端的归一化规则一致，否则损坏键会把任意载荷带进新闻模板。
    if (Objects.requireNonNull(value, "value").isEmpty() || value.length() > 64) {
      return false;
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= 'a' && character <= 'z')
          || (character >= '0' && character <= '9')
          || character == '_'
          || character == '-')) {
        return false;
      }
    }
    return true;
  }
}
