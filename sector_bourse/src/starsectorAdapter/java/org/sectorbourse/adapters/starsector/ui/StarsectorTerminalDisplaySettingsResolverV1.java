/*
 * 职责：把合并设置 JSON 转发给无状态 Rust ABI84，并严格解析终端显示策略。
 * 边界：只序列化 JSON、校验协议和构造 DTO，不决定默认值、范围、别名或工作区回退。
 * 失败语义：Rust 拒绝或畸形响应 fail-closed，禁止回退到 Java 显示策略公式。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;

/** 终端显示策略的 Starsector Rust 端口。 */
final class StarsectorTerminalDisplaySettingsResolverV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "settings", "warnings", "diagnosticCode")));
  private static final Set<String> SETTINGS_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "abbreviateLargeCreditAmounts",
                  "directionColorConvention",
                  "visibleOrderLimit",
                  "visibleFillLimit",
                  "visibleMarketLimit",
                  "visibleIndustryLimit",
                  "industryNamesPerMarketLimit",
                  "showEconomyPreview",
                  "showParticipantAttribution",
                  "showDiagnosticsWorkspace",
                  "initialWorkspace",
                  "uiLoggingEnabled",
                  "uiLoggingDetailed",
                  "reduceMotion")));

  static final StarsectorTerminalDisplaySettingsResolverV1 INSTANCE =
      new StarsectorTerminalDisplaySettingsResolverV1(
          SectorBourseNativeBridge::resolveTerminalDisplaySettings);

  private final UnaryOperator<String> nativeCall;

  StarsectorTerminalDisplaySettingsResolverV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  ResolutionV1 resolve(String settingsJson) {
    Objects.requireNonNull(settingsJson, "settingsJson");
    String response;
    try {
      response = nativeCall.apply(requestJson(settingsJson));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("terminal display settings native call failed", failure);
    }
    return parseResponse(response);
  }

  static String requestJson(String settingsJson) {
    Objects.requireNonNull(settingsJson, "settingsJson");
    return "{\"settings\":" + settingsJson + "}";
  }

  static ResolutionV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("terminal display settings response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "terminal display settings response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("terminal display settings fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("terminal display settings schema is unsupported");
    }
    Object status = root.get("status");
    Object settingsValue = root.get("settings");
    Object warningsValue = root.get("warnings");
    Object diagnostic = root.get("diagnosticCode");
    if (!(warningsValue instanceof List)) {
      throw new IllegalStateException("terminal display settings warnings are invalid");
    }
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || settingsValue != null
          || !((List<?>) warningsValue).isEmpty()) {
        throw new IllegalStateException(
            "terminal display settings failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"RESOLVED".equals(status) || diagnostic != null || !(settingsValue instanceof Map)) {
      throw new IllegalStateException("terminal display settings success payload is inconsistent");
    }
    Map<?, ?> fields = (Map<?, ?>) settingsValue;
    if (!fields.keySet().equals(SETTINGS_FIELDS)) {
      throw new IllegalStateException("terminal display settings entry fields are not canonical");
    }
    boolean abbreviate =
        requireBoolean(fields.get("abbreviateLargeCreditAmounts"), "abbreviateLargeCreditAmounts");
    PriceDirectionColorConvention direction =
        parseDirection(
            requireText(fields.get("directionColorConvention"), "directionColorConvention"));
    int visibleOrderLimit =
        requireInt(fields.get("visibleOrderLimit"), "visibleOrderLimit", 0L, Integer.MAX_VALUE);
    int visibleFillLimit =
        requireInt(fields.get("visibleFillLimit"), "visibleFillLimit", 0L, Integer.MAX_VALUE);
    int visibleMarketLimit =
        requireInt(fields.get("visibleMarketLimit"), "visibleMarketLimit", 0L, Integer.MAX_VALUE);
    int visibleIndustryLimit =
        requireInt(
            fields.get("visibleIndustryLimit"), "visibleIndustryLimit", 0L, Integer.MAX_VALUE);
    int industryNamesPerMarketLimit =
        requireInt(
            fields.get("industryNamesPerMarketLimit"),
            "industryNamesPerMarketLimit",
            0L,
            Integer.MAX_VALUE);
    boolean showEconomyPreview =
        requireBoolean(fields.get("showEconomyPreview"), "showEconomyPreview");
    boolean showParticipantAttribution =
        requireBoolean(fields.get("showParticipantAttribution"), "showParticipantAttribution");
    boolean showDiagnosticsWorkspace =
        requireBoolean(fields.get("showDiagnosticsWorkspace"), "showDiagnosticsWorkspace");
    WorkspaceId initialWorkspace =
        parseWorkspace(requireText(fields.get("initialWorkspace"), "initialWorkspace"));
    boolean uiLoggingEnabled = requireBoolean(fields.get("uiLoggingEnabled"), "uiLoggingEnabled");
    boolean uiLoggingDetailed =
        requireBoolean(fields.get("uiLoggingDetailed"), "uiLoggingDetailed");
    boolean reduceMotion = requireBoolean(fields.get("reduceMotion"), "reduceMotion");
    List<String> warnings = new ArrayList<String>();
    for (Object value : (List<?>) warningsValue) {
      warnings.add(requireText(value, "warning"));
    }
    return new ResolutionV1(
        new TerminalDisplaySettingsV1(
            abbreviate,
            direction,
            visibleOrderLimit,
            visibleFillLimit,
            visibleMarketLimit,
            visibleIndustryLimit,
            industryNamesPerMarketLimit,
            showEconomyPreview,
            showParticipantAttribution,
            showDiagnosticsWorkspace,
            initialWorkspace,
            uiLoggingEnabled,
            uiLoggingDetailed,
            reduceMotion),
        warnings);
  }

  private static boolean requireBoolean(Object value, String label) {
    if (!(value instanceof Boolean)) {
      throw new IllegalStateException("terminal display settings " + label + " is invalid");
    }
    return ((Boolean) value).booleanValue();
  }

  private static int requireInt(Object value, String label, long minimum, long maximum) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException("terminal display settings " + label + " is invalid");
    }
    long parsed = ((Long) value).longValue();
    if (parsed < minimum || parsed > maximum) {
      throw new IllegalStateException("terminal display settings " + label + " is out of range");
    }
    return Math.toIntExact(parsed);
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("terminal display settings " + label + " is invalid");
    }
    return (String) value;
  }

  private static PriceDirectionColorConvention parseDirection(String value) {
    try {
      return PriceDirectionColorConvention.valueOf(value);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("terminal display settings direction is unknown", failure);
    }
  }

  private static WorkspaceId parseWorkspace(String value) {
    java.util.Optional<WorkspaceId> parsed = WorkspaceId.fromId(value);
    if (!parsed.isPresent()) {
      throw new IllegalStateException("terminal display settings workspace is unknown");
    }
    return WorkspaceId.canonicalForNavigation(parsed.get());
  }

  /** 已解析设置与 Rust 回退诊断码。 */
  static final class ResolutionV1 {
    private final TerminalDisplaySettingsV1 settings;
    private final List<String> warnings;

    ResolutionV1(TerminalDisplaySettingsV1 settings, List<String> warnings) {
      this.settings = Objects.requireNonNull(settings, "settings");
      this.warnings =
          Collections.unmodifiableList(new ArrayList<String>(Objects.requireNonNull(warnings)));
    }

    TerminalDisplaySettingsV1 settings() {
      return settings;
    }

    List<String> warnings() {
      return warnings;
    }
  }
}
