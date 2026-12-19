/*
 * 测试职责：校验终止事件快照的跨语言规范 fixture。
 * 边界：只读事件证据，不触发终止流程或写 StateStore。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1;

/** 终止事件快照的冻结夹具检查。 */
class TerminationEventSnapshotRustParityTest {
  @Test
  void eventSnapshotMatchesSharedRustHashesAndCanonicalJson() throws IOException {
    Properties fixture =
        loadFixture("rust/fixtures/settlement/termination-event-snapshot-v1.properties");
    String source = loadText("rust/fixtures/settlement/termination-event-snapshot-v1.json");
    TerminationEventSnapshotV1 snapshot = TerminationEventSnapshotCodec.decode(source);

    assertEquals(fixture.getProperty("SnapshotStateHash"), snapshot.stateHash());
    assertEquals(fixture.getProperty("EventHash"), snapshot.events().get(0).eventHash());
    assertEquals(
        Long.parseLong(fixture.getProperty("TerminationFeeMinorUnits")),
        snapshot.events().get(0).terminationFee().minorUnits());
    assertEquals(source, TerminationEventSnapshotCodec.encode(snapshot));
  }

  private static Properties loadFixture(String path) throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(Paths.get(path))) {
      properties.load(input);
    }
    return properties;
  }

  private static String loadText(String path) throws IOException {
    return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8)
        .replaceFirst("\\s+$", "");
  }
}
