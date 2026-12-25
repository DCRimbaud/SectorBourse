/*
 * 职责：把 Starsector 的 saves 路径解析为 common 根目录，供 ABI158 数据集录制使用。
 * 边界：只读取稳定的启动属性并返回路径；不创建目录、不写文件、不缓存路径。
 * 失败语义：属性缺失、空值或非法路径返回空，由宿主按未绑定处理。
 */
package org.sectorbourse.adapters.starsector.telemetry;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Optional;

/** Starsector common 数据集根目录的无状态薄路径适配器。 */
public final class StarsectorCommonMarketDatasetDirectoryV1 {
  /** Starsector 启动参数中 saves 根目录的稳定系统属性名。 */
  public static final String SAVES_PATH_PROPERTY = "com.fs.starfarer.settings.paths.saves";

  private StarsectorCommonMarketDatasetDirectoryV1() {}

  /** 返回当前进程配置的 common 根目录；属性缺失或路径非法时为空。 */
  public static Optional<String> commonRoot() {
    try {
      String savesPath = System.getProperty(SAVES_PATH_PROPERTY);
      if (savesPath == null || savesPath.trim().isEmpty()) {
        return Optional.empty();
      }
      return Optional.of(commonRootForSavesPath(savesPath));
    } catch (RuntimeException failure) {
      return Optional.empty();
    }
  }

  /** 由明确的 saves 路径构造 common 根，供离线测试注入。 */
  static String commonRootForSavesPath(String savesPath) {
    if (savesPath == null || savesPath.trim().isEmpty()) {
      throw new IllegalArgumentException("saves path must not be empty");
    }
    Path root = Paths.get(savesPath, "common").toAbsolutePath().normalize();
    return root.toString();
  }
}
