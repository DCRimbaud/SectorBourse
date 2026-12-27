/*
 * 职责：把合并设置的生成 typed 输入转发给无状态 Rust ABI84，并消费终端显示策略。
 * 边界：只映射字段、校验生成结果和构造 DTO，不决定默认值、范围、别名或工作区回退。
 * 失败语义：Rust 拒绝或畸形响应 fail-closed，禁止回退到 Java 显示策略公式。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp084ResolveTerminalDisplaySettingsRequestV1T;
import sxb.protocol.SxbOp084ResolveTerminalDisplaySettingsResultV1T;
import sxb.protocol.SxbTerminalDisplaySettingsInputV1T;
import sxb.protocol.SxbTerminalDisplaySettingsPolicySettingsResultV1T;

/** 终端显示策略的 Starsector Rust 端口。 */
final class StarsectorTerminalDisplaySettingsResolverV1 {
  static final StarsectorTerminalDisplaySettingsResolverV1 INSTANCE =
      new StarsectorTerminalDisplaySettingsResolverV1(
          StarsectorTerminalDisplaySettingsResolverV1::invokeTyped);

  private final Function<
          SxbOp084ResolveTerminalDisplaySettingsRequestV1T,
          SxbOp084ResolveTerminalDisplaySettingsResultV1T>
      nativeCall;

  StarsectorTerminalDisplaySettingsResolverV1(
      Function<
              SxbOp084ResolveTerminalDisplaySettingsRequestV1T,
              SxbOp084ResolveTerminalDisplaySettingsResultV1T>
          nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  ResolutionV1 resolve(SxbTerminalDisplaySettingsInputV1T settings) {
    Objects.requireNonNull(settings, "settings");
    SxbOp084ResolveTerminalDisplaySettingsRequestV1T request =
        new SxbOp084ResolveTerminalDisplaySettingsRequestV1T();
    request.setSettings(settings);
    SxbOp084ResolveTerminalDisplaySettingsResultV1T response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("terminal display settings native call failed", failure);
    }
    return validate(response);
  }

  static ResolutionV1 validate(SxbOp084ResolveTerminalDisplaySettingsResultV1T response) {
    if (response == null) {
      throw new IllegalStateException("terminal display settings typed result is null");
    }
    SxbTerminalDisplaySettingsPolicySettingsResultV1T fields = response.getSettings();
    String[] warningsValue = response.getWarnings();
    if (warningsValue == null) {
      throw new IllegalStateException("terminal display settings warnings are invalid");
    }
    if (fields == null) {
      throw new IllegalStateException("terminal display settings success payload is inconsistent");
    }
    boolean abbreviate = fields.getAbbreviateLargeCreditAmounts();
    PriceDirectionColorConvention direction =
        parseDirection(
            requireText(fields.getDirectionColorConvention(), "directionColorConvention"));
    PlayerFactionColorPresetV1 playerFactionColorPreset =
        parsePlayerFactionColorPreset(
            requireText(fields.getPlayerFactionColorPreset(), "playerFactionColorPreset"));
    int visibleOrderLimit = requireInt(fields.getVisibleOrderLimit(), "visibleOrderLimit");
    int visibleFillLimit = requireInt(fields.getVisibleFillLimit(), "visibleFillLimit");
    int visibleMarketLimit = requireInt(fields.getVisibleMarketLimit(), "visibleMarketLimit");
    int visibleIndustryLimit = requireInt(fields.getVisibleIndustryLimit(), "visibleIndustryLimit");
    int industryNamesPerMarketLimit =
        requireInt(fields.getIndustryNamesPerMarketLimit(), "industryNamesPerMarketLimit");
    boolean showEconomyPreview = fields.getShowEconomyPreview();
    boolean showParticipantAttribution = fields.getShowParticipantAttribution();
    boolean showDiagnosticsWorkspace = fields.getShowDiagnosticsWorkspace();
    WorkspaceId initialWorkspace =
        parseWorkspace(requireText(fields.getInitialWorkspace(), "initialWorkspace"));
    boolean uiLoggingEnabled = fields.getUiLoggingEnabled();
    boolean uiLoggingDetailed = fields.getUiLoggingDetailed();
    boolean reduceMotion = fields.getReduceMotion();
    List<String> warnings = new ArrayList<String>(warningsValue.length);
    for (String value : warningsValue) {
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
            reduceMotion,
            playerFactionColorPreset),
        warnings);
  }

  private static int requireInt(long parsed, String label) {
    if (parsed < 0L || parsed > Integer.MAX_VALUE) {
      throw new IllegalStateException("terminal display settings " + label + " is out of range");
    }
    return Math.toIntExact(parsed);
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException("terminal display settings " + label + " is invalid");
    }
    return value;
  }

  private static PriceDirectionColorConvention parseDirection(String value) {
    try {
      return PriceDirectionColorConvention.valueOf(value);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("terminal display settings direction is unknown", failure);
    }
  }

  private static PlayerFactionColorPresetV1 parsePlayerFactionColorPreset(String value) {
    return PlayerFactionColorPresetV1.fromValue(value)
        .orElseThrow(
            () ->
                new IllegalStateException(
                    "terminal display settings player faction color preset is unknown"));
  }

  private static WorkspaceId parseWorkspace(String value) {
    java.util.Optional<WorkspaceId> parsed = WorkspaceId.fromId(value);
    if (!parsed.isPresent()) {
      throw new IllegalStateException("terminal display settings workspace is unknown");
    }
    return WorkspaceId.canonicalForNavigation(parsed.get());
  }

  private static SxbOp084ResolveTerminalDisplaySettingsResultV1T invokeTyped(
      SxbOp084ResolveTerminalDisplaySettingsRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.RESOLVE_TERMINAL_DISPLAY_SETTINGS,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "resolve-terminal-display-settings");
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.RESOLVED);
    return GeneratedLiveOperationBindingsV1.requireResultOp084(response);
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
