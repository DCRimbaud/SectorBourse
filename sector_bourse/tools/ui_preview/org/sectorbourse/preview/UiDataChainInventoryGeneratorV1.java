/*
 * 职责：把生产 UI 数据链自动清单输出为确定 JSON，供 Rust 验证器与离线门禁对拍。
 * 边界：只读取生产 inventory 生成器，不访问游戏运行时、文件系统或共享证据目录。
 * 失败语义：清单校验不通过时以非零状态退出，不输出可被误认为通过的部分清单。
 * 最近修改：2026-12-24。
 */
package org.sectorbourse.preview;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.sectorbourse.adapters.starsector.ui.framework.TradingWorkstationProductionSceneV1;
import org.sectorbourse.ui.UiDataChainInventoryV1;

/** 生产 UI 数据链清单生成器命令行入口。 */
public final class UiDataChainInventoryGeneratorV1 {
  private UiDataChainInventoryGeneratorV1() {}

  public static void main(String[] args) throws IOException {
    PriceChartProjectionPreviewTransportV1.bind();
    UiDataChainInventoryV1 inventory = TradingWorkstationProductionSceneV1.productionInventory();
    UiDataChainInventoryV1.Report report = inventory.validate();
    if (!report.passed()) {
      throw new IllegalStateException(report.summary());
    }
    String json = inventory.toJson();
    if (args.length > 0) {
      Path output = Path.of(args[0]).toAbsolutePath();
      if (output.getParent() != null) {
        Files.createDirectories(output.getParent());
      }
      Files.write(output, json.getBytes(StandardCharsets.UTF_8));
      return;
    }
    System.out.print(json);
  }
}
