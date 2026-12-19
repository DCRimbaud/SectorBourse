// 保护终止存储快照队列排序的跨语言一致性：计划标识按数值长度而非字典长度跨越十进制边界。
// 通过共享夹具属性文件驱动，固定冻结排序语义。
// 失败时优先核对夹具文件与比较函数中的长度计算方式。

package org.sectorbourse.contracts.settlement;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/** 针对终止存储快照的跨语言规范顺序检查。 */
class TerminationStoreSnapshotOrderingTest {
  @Test
  void queueOrderUsesNumericPlanLengthAcrossDecimalBoundary() throws Exception {
    Properties fixture = new Properties();
    Path path = Paths.get("rust/fixtures/settlement/termination-queue-order-v1.properties");
    try (InputStream input = Files.newInputStream(path)) {
      fixture.load(input);
    }
    String shortPlan = fixture.getProperty("ShortPlanId");
    String longPlan = fixture.getProperty("LongPlanId");
    String shortAccount = fixture.getProperty("ShortAccountId");
    String longAccount = fixture.getProperty("LongAccountId");
    String expectedFirst = fixture.getProperty("ExpectedFirstPlanId");
    String expectedSecond = fixture.getProperty("ExpectedSecondPlanId");

    assertTrue(shortPlan.length() < longPlan.length());
    assertTrue(shortPlan.equals(expectedFirst));
    assertTrue(longPlan.equals(expectedSecond));
    assertTrue(
        TerminationStoreSnapshotV1.compareQueueOrder(shortPlan, shortAccount, longPlan, longAccount)
            < 0);
    assertTrue(
        TerminationStoreSnapshotV1.compareQueueOrder(longPlan, longAccount, shortPlan, shortAccount)
            > 0);
  }
}
