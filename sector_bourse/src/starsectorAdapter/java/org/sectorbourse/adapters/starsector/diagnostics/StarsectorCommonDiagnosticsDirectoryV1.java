/*
 * 职责：把 Starsector 启动参数中的 saves 路径解析为 common 诊断子目录的绝对路径。
 * 字节码依据：StarfarerSettings$1 将 common 文件定位为
 * StarfarerSettings.savesProperty() + "/common/" + name；savesProperty() 读取
 * com.fs.starfarer.settings.paths.saves。路径规范化只使用字符串，不加载脚本类加载器禁止的文件 API。
 * 最近修改：2026-12-26。
 */
package org.sectorbourse.adapters.starsector.diagnostics;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Starsector common 诊断目录的无状态薄路径适配器。 */
public final class StarsectorCommonDiagnosticsDirectoryV1 {
  /** Starsector 启动参数中 saves 根目录的稳定系统属性名。 */
  public static final String SAVES_PATH_PROPERTY = "com.fs.starfarer.settings.paths.saves";

  private StarsectorCommonDiagnosticsDirectoryV1() {}

  /** 返回当前进程配置的 incident 根目录；属性缺失或路径非法时为空。 */
  public static Optional<String> incidentsRoot() {
    return resolveFromProperty("common", "sector_bourse", "diagnostics", "incidents");
  }

  /** 从启动参数属性解析 saves 下指定子目录；缺失、空白或非法路径返回空。 */
  static Optional<String> resolveFromProperty(String... relativeSegments) {
    try {
      String savesPath = System.getProperty(SAVES_PATH_PROPERTY);
      if (savesPath == null || savesPath.trim().isEmpty()) {
        return Optional.empty();
      }
      return Optional.of(resolveFromSavesPath(savesPath, relativeSegments));
    } catch (RuntimeException failure) {
      return Optional.empty();
    }
  }

  /** 由明确的 saves 路径构造诊断根，供离线测试注入而不修改全局系统属性。 */
  static String incidentsRootForSavesPath(String savesPath) {
    return resolveFromSavesPath(savesPath, "common", "sector_bourse", "diagnostics", "incidents");
  }

  /**
   * 把 saves 路径与相对子路径拼接为绝对规范路径。
   *
   * <p>Starsector 脚本类加载器禁止直接加载 {@code java.nio.file.File*} 与 {@code java.io.File}；
   * 这里仅按当前平台分隔符做词法规范化，不访问磁盘，也不解析符号链接。
   */
  public static String resolveFromSavesPath(String savesPath, String... relativeSegments) {
    if (savesPath == null || savesPath.trim().isEmpty()) {
      throw new IllegalArgumentException("saves path must not be empty");
    }
    if (savesPath.indexOf('\u0000') >= 0) {
      throw new IllegalArgumentException("saves path must not contain NUL");
    }
    String normalizedSaves = savesPath.trim().replace('\\', '/');
    String combined;
    if (isAbsoluteNormalized(normalizedSaves)) {
      combined = normalizedSaves;
    } else {
      String userDir = System.getProperty("user.dir", ".");
      combined = userDir.replace('\\', '/') + "/" + normalizedSaves;
    }
    StringBuilder joined = new StringBuilder(combined);
    if (relativeSegments != null) {
      for (String segment : relativeSegments) {
        if (segment == null || segment.trim().isEmpty()) {
          throw new IllegalArgumentException("saves subdirectory segment must not be empty");
        }
        joined.append('/').append(segment.replace('\\', '/'));
      }
    }
    return normalizeAbsolute(joined.toString()).toString();
  }

  private static boolean isAbsoluteNormalized(String path) {
    if (path.startsWith("/")) {
      return true;
    }
    return path.length() >= 3
        && isAsciiLetter(path.charAt(0))
        && path.charAt(1) == ':'
        && path.charAt(2) == '/';
  }

  private static String normalizeAbsolute(String path) {
    String rootPrefix;
    String remainder;
    if (path.length() >= 3
        && isAsciiLetter(path.charAt(0))
        && path.charAt(1) == ':'
        && path.charAt(2) == '/') {
      rootPrefix = path.substring(0, 2) + "/";
      remainder = path.substring(3);
    } else if (path.startsWith("//")) {
      int serverEnd = path.indexOf('/', 2);
      if (serverEnd <= 2) {
        throw new IllegalArgumentException("UNC path is missing a server name");
      }
      int shareEnd = path.indexOf('/', serverEnd + 1);
      String share =
          shareEnd < 0 ? path.substring(serverEnd + 1) : path.substring(serverEnd + 1, shareEnd);
      if (share.isEmpty()) {
        throw new IllegalArgumentException("UNC path is missing a share name");
      }
      rootPrefix = "//" + path.substring(2, serverEnd) + "/" + share + "/";
      remainder = shareEnd < 0 ? "" : path.substring(shareEnd + 1);
    } else if (path.startsWith("/")) {
      rootPrefix = "/";
      remainder = path.substring(1);
    } else {
      throw new IllegalArgumentException("resolved saves path must be absolute");
    }

    List<String> segments = new ArrayList<String>();
    for (String part : remainder.split("/")) {
      if (part.isEmpty() || ".".equals(part)) {
        continue;
      }
      if ("..".equals(part)) {
        if (!segments.isEmpty()) {
          segments.remove(segments.size() - 1);
        }
        continue;
      }
      segments.add(part);
    }
    StringBuilder result = new StringBuilder(rootPrefix);
    for (int index = 0; index < segments.size(); index++) {
      if (index > 0) {
        result.append('/');
      }
      result.append(segments.get(index));
    }
    String normalized = result.toString();
    String osName = System.getProperty("os.name", "");
    return osName.toLowerCase(Locale.ROOT).contains("win")
        ? normalized.replace('/', '\\')
        : normalized;
  }

  private static boolean isAsciiLetter(char value) {
    return (value >= 'a' && value <= 'z') || (value >= 'A' && value <= 'Z');
  }
}
