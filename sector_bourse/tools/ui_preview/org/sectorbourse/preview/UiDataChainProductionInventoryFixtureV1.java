/*
 * 职责：从真实生产 retained 场景重新生成 Rust UI 数据链门禁夹具，避免人工编辑摘要漂移。
 * 边界：只调用生产 inventory 的确定性输出并原子覆盖指定夹具文件；不生成清单内容、不读取游戏或存档。
 * 失败语义：参数数量错误或路径不可写立即失败，调用方不得把测试输出当成已更新的夹具。
 */
package org.sectorbourse.preview;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.sectorbourse.adapters.starsector.ui.framework.TradingWorkstationProductionSceneV1;

/** 开发门禁工具：把生产场景真实收集的 inventory 写回跨语言夹具。 */
public final class UiDataChainProductionInventoryFixtureV1 {
  private UiDataChainProductionInventoryFixtureV1() {}

  public static void main(String[] args) throws Exception {
    if (args.length != 1) {
      throw new IllegalArgumentException("expected exactly one fixture output path");
    }
    PriceChartProjectionPreviewTransportV1.bind();
    Path target = Path.of(args[0]).toAbsolutePath().normalize();
    Path parent = target.getParent();
    if (parent == null) {
      throw new IllegalArgumentException("fixture path has no parent directory: " + target);
    }
    Files.createDirectories(parent);
    Path temporary = Files.createTempFile(parent, "ui-data-chain-", ".tmp");
    try {
      String json = TradingWorkstationProductionSceneV1.productionInventory().toJson();
      Files.writeString(temporary, json, StandardCharsets.UTF_8);
      Files.move(
          temporary,
          target,
          StandardCopyOption.REPLACE_EXISTING,
          StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(temporary);
    }
    System.out.println("wrote production UI data-chain fixture: " + target);
  }
}
