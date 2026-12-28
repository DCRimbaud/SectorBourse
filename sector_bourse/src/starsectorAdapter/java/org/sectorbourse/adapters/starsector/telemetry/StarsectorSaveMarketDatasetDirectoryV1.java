/*
 * 职责：把当前 Starsector 存档槽解析为训练集作用域根，并在存档持久化数据中维护采集作用域标识。
 * 边界：只读取 saves 启动属性、CampaignEngine 当前存档目录名和一个非业务元数据键；
 *       不创建目录、不写文件、不解析业务快照，也不产生跨 Campaign 静态业务状态。
 * 失败语义：路径属性缺失、存档目录名非法、实现类型不符或作用域值损坏时返回空或拒绝，
 *           由录制器按不可用处理，不能回退到 common 目录污染其他存档。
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

/** 当前存档槽内训练数据集根目录的无状态薄适配器。 */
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
  private static final String DATASET_DIRECTORY = "sector_bourse";
  private static final String DATASETS_DIRECTORY = "datasets";

  private StarsectorSaveMarketDatasetDirectoryV1() {}

  /**
   * 返回当前存档目录下的数据集作用域根。
   *
   * <p>根目录布局为 {@code <saveDir>/sector_bourse/datasets/<scopeId>}；Rust 在其下写入 {@code
   * market-dataset-v1} 和 {@code company-disruption-observation-v1}。首次缺少作用域标识时，
   * 仅在采集路径被实际解析时创建并写入存档持久化数据。
   */
  public static Optional<String> datasetScopeRoot() {
    try {
      SectorAPI sector = Global.getSector();
      if (!(sector instanceof CampaignEngine)) {
        return Optional.empty();
      }
      String savesPath = System.getProperty(SAVES_PATH_PROPERTY);
      String saveDirName = ((CampaignEngine) sector).getSaveDirName();
      String scopeId = ensureScopeId(sector.getPersistentData());
      return scopeRootFor(savesPath, saveDirName, scopeId);
    } catch (RuntimeException failure) {
      return Optional.empty();
    }
  }

  /**
   * 判断当前存档是否已经带有训练采集作用域标识。
   *
   * <p>读档绑定阶段用它区分“已有绑定的同一存档”和“尚未绑定过采集数据的旧存档”，避免同一存档 重载后重复排队当日观察造成伪分支冲突。缺失或损坏都在下一次实际采集解析时
   * fail-closed。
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

  /** 由明确的 saves 根、当前存档目录名和作用域构造根路径，供生产与离线测试共用。 */
  static Optional<String> scopeRootFor(String savesPath, String saveDirName, String scopeId) {
    if (isBlank(savesPath) || isBlank(saveDirName) || !SAFE_SCOPE.matcher(scopeId).matches()) {
      return Optional.empty();
    }
    String checkedSaveDir = saveDirName.trim();
    if (!checkedSaveDir.equals(saveDirName)
        || ".".equals(checkedSaveDir)
        || "..".equals(checkedSaveDir)
        || checkedSaveDir.indexOf('/') >= 0
        || checkedSaveDir.indexOf('\\') >= 0
        || checkedSaveDir.indexOf(':') >= 0
        || checkedSaveDir.indexOf('\0') >= 0) {
      return Optional.empty();
    }
    try {
      // 只允许 saves 根下的单个普通目录名，禁止绝对路径、盘符、父目录穿越和额外层级。
      return Optional.of(
          StarsectorCommonDiagnosticsDirectoryV1.resolveFromSavesPath(
              savesPath, checkedSaveDir, DATASET_DIRECTORY, DATASETS_DIRECTORY, scopeId));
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
