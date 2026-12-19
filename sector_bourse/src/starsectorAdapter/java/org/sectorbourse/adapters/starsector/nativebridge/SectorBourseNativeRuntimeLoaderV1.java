/*
 * 职责：从当前 Mod 目录解析并加载打包的 Rust 生产 DLL。
 * 输入输出：ModSpec 路径与平台标识输入；ABI probe 结果输出。
 * 边界：只解析 Windows x64 产物，不搜索游戏安装目录、用户目录或工作目录中的同名 DLL。
 * 失败语义：路径、平台或 ABI 不匹配时返回显式不可用，不尝试加载任意候选文件。
 * 最近修改：2026-12-09 22:15:00 +08:00。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Locale;
import java.util.Objects;

/** Starsector Mod 目录内的 Rust DLL 加载入口。 */
public final class SectorBourseNativeRuntimeLoaderV1 {
  /** 生产 DLL 在 Mod 目录内的相对路径。 */
  public static final String WINDOWS_X64_RELATIVE_PATH =
      "native/windows-x64/sector_bourse_core.dll";

  private SectorBourseNativeRuntimeLoaderV1() {}

  /**
   * 从当前 Mod 根目录加载唯一生产 DLL。
   *
   * @param modPath Starsector ModSpec 返回的 Mod 根目录
   * @return ABI probe 结果；非 Windows x64 或文件不存在时显式不可用
   */
  public static SectorBourseNativeBridge.ProbeResult loadBundled(String modPath) {
    String requiredPath = Objects.requireNonNull(modPath, "modPath");
    if (!isWindowsX64()) {
      return unavailable("SXB-NATIVE-PLATFORM-UNSUPPORTED");
    }
    String separator = requiredPath.endsWith("/") || requiredPath.endsWith("\\") ? "" : "/";
    String library = requiredPath + separator + WINDOWS_X64_RELATIVE_PATH;
    // Starsector 的脚本类加载器禁止 Files 文件探测；直接把唯一规范路径交给受控 load，
    // 缺失、权限和 ABI 错误由 bridge 的显式失败分支处理。
    return SectorBourseNativeBridge.probe(library);
  }

  /** 判断当前 JVM 是否为受支持的 Windows x64 宿主。 */
  private static boolean isWindowsX64() {
    String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
    return os.contains("windows") && ("amd64".equals(arch) || "x86_64".equals(arch));
  }

  /** 构造不加载任何路径的不可用结果。 */
  private static SectorBourseNativeBridge.ProbeResult unavailable(String diagnosticCode) {
    return SectorBourseNativeBridge.ProbeResult.unavailable(diagnosticCode);
  }
}
