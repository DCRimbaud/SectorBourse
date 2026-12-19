/*
 * 职责：声明 OrderRestoreRustParityTest 的模块契约。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.order;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.RuntimeOrderSnapshotCodec;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1;

class OrderRestoreRustParityTest {
  @Test
  void javaStoreRestoresSharedRustCanonicalSnapshot() throws IOException {
    String source =
        new String(
                Files.readAllBytes(Paths.get("rust/fixtures/order/order-restore-snapshot-v1.json")),
                StandardCharsets.UTF_8)
            .replaceFirst("(?:\\r?\\n)+\\z", "");
    RuntimeCashOrderSnapshotV1 snapshot = RuntimeOrderSnapshotCodec.decode(source);
    CashOrderTestFixture target = new CashOrderTestFixture();

    target.orders.restoreSnapshot(snapshot);

    assertEquals(snapshot, target.orders.captureSnapshot());
  }
}
