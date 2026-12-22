/*
 * 职责：把 Starsector 启动参数中的 saves 路径解析为 common 诊断子目录的绝对路径。
 * 字节码依据：StarfarerSettings$1 将 common 文件定位为
 * StarfarerSettings.savesProperty() + "/common/" + name；savesProperty() 读取
 * com.fs.starfarer.settings.paths.saves。这里不调用内部混淆方法，不缓存路径，缺失即 fail closed。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.diagnostics;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Optional;

/** Starsector common 诊断目录的无状态薄路径适配器。 */
public final class StarsectorCommonDiagnosticsDirectoryV1 {
  /** Starsector 启动参数中 saves 根目录的稳定系统属性名。 */
  public static final String SAVES_PATH_PROPERTY = "com.fs.starfarer.settings.paths.saves";

  private StarsectorCommonDiagnosticsDirectoryV1() {}

  /** 返回当前进程配置的 incident 根目录；属性缺失或路径非法时为空。 */
  public static Optional<String> incidentsRoot() {
    try {
      String savesPath = System.getProperty(SAVES_PATH_PROPERTY);
      if (savesPath == null || savesPath.trim().isEmpty()) {
        return Optional.empty();
      }
      return Optional.of(incidentsRootForSavesPath(savesPath));
    } catch (RuntimeException failure) {
      return Optional.empty();
    }
  }

  /** 由明确的 saves 路径构造诊断根，供离线测试注入而不修改全局系统属性。 */
  static String incidentsRootForSavesPath(String savesPath) {
    if (savesPath == null || savesPath.trim().isEmpty()) {
      throw new IllegalArgumentException("saves path must not be empty");
    }
    Path root =
        Paths.get(savesPath, "common", "sector_bourse", "diagnostics", "incidents")
            .toAbsolutePath()
            .normalize();
    return root.toString();
  }
}
