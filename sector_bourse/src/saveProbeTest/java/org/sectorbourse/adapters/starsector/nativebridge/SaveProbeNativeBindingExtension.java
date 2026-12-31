/*
 * 测试职责：在 saveProbeTest 每个测试类运行前显式加载并校验唯一 release Rust DLL，
 * 使真实适配器路径与生产 JNI 符号保持同一传输，而不是回退到普通 test 的离线替身。
 * 边界：只位于 saveProbeTest 源集，不进入发布 JAR，不读写游戏或存档。
 * 失败语义：DLL 路径缺失、加载失败或 ABI 不匹配时立即让整个测试任务失败。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/** 为原生适配器探针提供确定性的进程级 DLL 预加载。 */
public final class SaveProbeNativeBindingExtension implements BeforeAllCallback {
  private static final AtomicBoolean VERIFIED = new AtomicBoolean(false);

  @Override
  public void beforeAll(ExtensionContext context) {
    if (!VERIFIED.compareAndSet(false, true)) {
      return;
    }
    String library = System.getProperty("sxb.saveProbe.nativeLibrary", "").trim();
    if (library.isEmpty()) {
      throw new IllegalStateException("sxb.saveProbe.nativeLibrary is not configured");
    }
    SectorBourseNativeBridge.ProbeResult result = SectorBourseNativeBridge.probe(library);
    if (!result.available()) {
      throw new IllegalStateException(
          "native ABI probe failed: " + result.diagnosticCode() + " for " + library);
    }
  }
}
