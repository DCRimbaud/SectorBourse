/*
 * 职责：把 saves 根目录解析为当前战役的独立训练归档根，并在存档持久化数据中维护采集作用域标识。
 * 边界：只读取 saves 启动属性、CampaignEngine 的持久化元数据键和非业务作用域标识；
 *       不按单个存档槽拆目录、不创建目录、不写文件、不解析业务快照，也不产生跨 Campaign 静态业务状态。
 * 失败语义：路径属性缺失、实现类型不符或作用域值损坏时返回空或拒绝，由录制器按不可用处理；
 *           禁止回退到 common 或某个存档槽，以免覆盖、删除或复制存档槽时带走训练归档。
 */
package org.sectorbourse.adapters.starsector.telemetry;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.campaign.CampaignEngine;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCommonDiagnosticsDirectoryV1;

/** 当前战役共享训练归档根目录的无状态薄适配器。 */
public final class StarsectorSaveMarketDatasetDirectoryV1 {
  /** Starsector 启动参数中 saves 根目录的稳定系统属性名。 */
  public static final String SAVES_PATH_PROPERTY = "com.fs.starfarer.settings.paths.saves";

  /**
   * 训练采集作用域在存档 persistent-data 中的独立元数据键。
   *
   * <p>它只负责隔离按存档保存的非权威训练数据，不参与 Rust 业务快照或交易状态哈希。
   */
  public static final String DATASET_SCOPE_KEY = "sector_bourse.dataset_scope.v1";

  private static final Pattern SAFE_SCOPE = Pattern.compile("[A-Za-z0-9._-]{1,128}");
  private static final String TRAINING_ARCHIVE_DIRECTORY = "sector_bourse_training";

  private StarsectorSaveMarketDatasetDirectoryV1() {}

  /**
   * 返回当前战役共享的训练归档根。
   *
   * <p>根目录布局为 {@code <saves>/sector_bourse_training/<scopeId>}。
   *
   * <p>同一战役的自动存档、手动存档、另存为和覆盖旧档都写入同一归档，删除某个存档槽不会删除训练数据。
   *
   * <p>Rust 在其下写入 {@code market-dataset-v1} 和 {@code company-disruption-observation-v1}。
   *
   * <p>首次缺少作用域标识时，仅在采集路径被实际解析时创建并写入存档持久化数据。
   */
  public static Optional<String> datasetScopeRoot() {
    try {
      SectorAPI sector = Global.getSector();
      if (!(sector instanceof CampaignEngine)) {
        return Optional.empty();
      }
      String savesPath = System.getProperty(SAVES_PATH_PROPERTY);
      String scopeId = ensureScopeId(sector.getPersistentData());
      return scopeRootFor(savesPath, scopeId);
    } catch (RuntimeException failure) {
      return Optional.empty();
    }
  }

  /**
   * 判断当前存档是否已经带有训练采集作用域标识。
   *
   * <p>读档绑定阶段用它区分“已有绑定的同一战役”和“尚未绑定过采集数据的旧存档”。
   *
   * <p>避免同一存档重载后重复排队当日观察。缺失或损坏都在下一次实际采集解析时 fail-closed。
   */
  public static boolean hasDatasetScope() {
    try {
      SectorAPI sector = Global.getSector();
      if (!(sector instanceof CampaignEngine)) {
        return false;
      }
      Map<String, Object> persistentData = sector.getPersistentData();
      return persistentData != null && persistentData.get(DATASET_SCOPE_KEY) != null;
    } catch (RuntimeException failure) {
      return false;
    }
  }

  /** 由明确的 saves 根和作用域构造共享训练归档路径，供生产与离线测试共用。 */
  static Optional<String> scopeRootFor(String savesPath, String scopeId) {
    if (isBlank(savesPath)
        || isBlank(scopeId)
        || !SAFE_SCOPE.matcher(scopeId).matches()
        || ".".equals(scopeId)
        || "..".equals(scopeId)) {
      return Optional.empty();
    }
    try {
      // 作用域标识只允许作为 saves 根下的单层普通目录名，禁止绝对路径、盘符和父目录穿越。
      return Optional.of(
          StarsectorCommonDiagnosticsDirectoryV1.resolveFromSavesPath(
              savesPath, TRAINING_ARCHIVE_DIRECTORY, scopeId));
    } catch (RuntimeException failure) {
      return Optional.empty();
    }
  }

  /** 读取或首次生成存档内稳定的采集作用域标识；已有损坏值直接拒绝而不是悄悄覆盖。 */
  static String ensureScopeId(Map<String, Object> persistentData) {
    if (persistentData == null) {
      throw new IllegalStateException("campaign persistent data is unavailable");
    }
    Object existing = persistentData.get(DATASET_SCOPE_KEY);
    if (existing == null) {
      String created = "ds-" + UUID.randomUUID().toString().replace("-", "");
      persistentData.put(DATASET_SCOPE_KEY, created);
      return created;
    }
    if (!(existing instanceof String) || !SAFE_SCOPE.matcher((String) existing).matches()) {
      throw new IllegalStateException("save dataset scope is invalid");
    }
    return (String) existing;
  }

  private static boolean isBlank(String value) {
    return value == null || value.trim().isEmpty();
  }
}
