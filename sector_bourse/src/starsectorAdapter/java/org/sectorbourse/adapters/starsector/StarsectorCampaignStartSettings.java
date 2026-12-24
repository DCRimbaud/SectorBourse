/*
 * 职责：读取当前宿主合并设置，并把冻结、规范编码、严格解码与估值政策核对委托给 Rust ABI130 投影器。
 * 边界：只处理 LunaLib 读取、警告记录和投影器调用，不解析配置字段、不计算摘要、不校验范围或枚举。
 * 失败语义：宿主设置读取失败时提交空对象由 Rust 使用默认策略；Rust 拒绝或投影失败时 fail-closed。
 */
package org.sectorbourse.adapters.starsector;

import java.util.Objects;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.adapters.starsector.settings.StarsectorCampaignStartConfigurationProjectionV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import sxb.protocol.SxbNpcEquityBootstrapPlanValuationPolicyViewV1T;

/** Starsector 当前设置到 Rust 冻结开局配置的窄适配器。 */
public final class StarsectorCampaignStartSettings {
  private static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";
  private static final Logger LOG = Logger.getLogger(StarsectorCampaignStartSettings.class);
  private static final StarsectorCampaignStartConfigurationProjectionV1 PROJECTION =
      StarsectorCampaignStartConfigurationProjectionV1.INSTANCE;

  private StarsectorCampaignStartSettings() {}

  /** 从当前宿主设置生成仅用于新战役及其首次保存的开局配置。 */
  public static CampaignStartConfigurationV1 loadCurrent() {
    return loadCurrent(loadMergedSettings(), PROJECTION);
  }

  /**
   * 按存档中的模型版本和参数核对估值政策，并返回 Rust 重建的只读政策。
   *
   * @param configuration 已冻结开局配置
   * @return Rust 核对后的估值策略
   * @throws IllegalArgumentException 模型版本不支持或哈希不匹配时抛出
   */
  public static SxbNpcEquityBootstrapPlanValuationPolicyViewV1T resolveValuationPolicy(
      CampaignStartConfigurationV1 configuration) {
    return resolveValuationPolicy(configuration, PROJECTION);
  }

  /**
   * 编码随 committed 快照冻结的开局配置。
   *
   * @param configuration 已校验的开局配置
   * @return Rust 生成的版本化二进制快照
   */
  public static byte[] encodeFrozen(CampaignStartConfigurationV1 configuration) {
    return encodeFrozen(configuration, PROJECTION);
  }

  /**
   * 解码并严格校验 committed 快照中的冻结开局配置。
   *
   * @param source Rust 生成的版本化二进制快照
   * @return Rust 重建且摘要一致的配置
   * @throws IllegalArgumentException 快照结构、范围或摘要不一致时抛出
   */
  public static CampaignStartConfigurationV1 decodeFrozen(byte[] source) {
    return decodeFrozen(source, PROJECTION);
  }

  static CampaignStartConfigurationV1 loadCurrent(
      String mergedSettingsJson, StarsectorCampaignStartConfigurationProjectionV1 projection) {
    Objects.requireNonNull(mergedSettingsJson, "mergedSettingsJson");
    Objects.requireNonNull(projection, "projection");
    StarsectorCampaignStartConfigurationProjectionV1.FreezeResultV1 result =
        projection.freezeCurrent(mergedSettingsJson);
    for (String warning : result.warnings()) {
      LOG.warn("[SXB][CAMPAIGN_START] " + warning);
    }
    return result.configuration();
  }

  static SxbNpcEquityBootstrapPlanValuationPolicyViewV1T resolveValuationPolicy(
      CampaignStartConfigurationV1 configuration,
      StarsectorCampaignStartConfigurationProjectionV1 projection) {
    return Objects.requireNonNull(projection, "projection").resolveValuationPolicy(configuration);
  }

  static byte[] encodeFrozen(
      CampaignStartConfigurationV1 configuration,
      StarsectorCampaignStartConfigurationProjectionV1 projection) {
    return Objects.requireNonNull(projection, "projection").encodeFrozen(configuration);
  }

  static CampaignStartConfigurationV1 decodeFrozen(
      byte[] source, StarsectorCampaignStartConfigurationProjectionV1 projection) {
    return Objects.requireNonNull(projection, "projection").decodeFrozen(source);
  }

  private static String loadMergedSettings() {
    try {
      return LunaSettingsBridge.load(SETTINGS_PATH).toString();
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][CAMPAIGN_START] Campaign start settings could not be read; using Rust defaults.",
          failure);
      return "{}";
    }
  }
}
