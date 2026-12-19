/*
 * SXB-FILE-HEADER:BEGIN
 * 文件：MarginCapacitySnapshotRustParityTest.java
 * 模块：org.sectorbourse.adapters.persistence.memory
 * 主要类型：MarginCapacitySnapshotRustParityTest
 *
 * 职责：
 *   使用共享冻结 fixture 校验保证金容量快照的 canonical JSON、stateHash、held
 *   总量、条目排序和严格失败边界。
 *
 * 边界与不变量：
 *   测试只读 fixture 和内存对象，不调用 JNI、不写 StateStore、不执行订单或账本命令。
 *
 * 最近修改：2026-12-19 15:26:51 +08:00
 * SXB-FILE-HEADER:END
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.MarginCapacityEntryStatusV1;
import org.sectorbourse.contracts.risk.MarginCapacityEntryV1;
import org.sectorbourse.contracts.risk.MarginCapacitySnapshotV1;

/** 只读保证金容量编解码器与冻结 fixture 的双向一致性检查。 */
class MarginCapacitySnapshotRustParityTest {
  private static final String FIXTURE = "rust/fixtures/risk/margin-capacity-journal-v1.json";
  private static final int MAX_JSON_CHARS = 33_554_432;
  private static final String POLICY_HASH =
      "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

  @Test
  void decodesExactRustFixtureAndRoundTripsWithoutChange() throws IOException {
    String source = loadText();
    MarginCapacitySnapshotV1 snapshot = MarginCapacitySnapshotCodec.decode(source);

    assertEquals(
        "629e61ce90365497a93e7c398a7f09d28c38bb808febb1604783a0effbd65179", snapshot.stateHash());
    assertEquals(1_000L, snapshot.totalHeld().minorUnits());
    assertEquals(3, snapshot.entries().size());
    assertEquals("reservation-a", snapshot.entries().get(0).reservationId());
    assertEquals("reservation-b", snapshot.entries().get(1).reservationId());
    assertEquals("reservation-c", snapshot.entries().get(2).reservationId());
    assertEquals(source, MarginCapacitySnapshotCodec.encode(snapshot));
  }

  @Test
  void rejectsUnknownMissingDuplicateAndNonCanonicalFields() throws IOException {
    String source = loadText();
    String accountField = "\"account_id\":\"acct-margin-codec\"";

    assertThrows(
        IllegalArgumentException.class,
        () -> MarginCapacitySnapshotCodec.decode(replaceOnce(source, "{", "{\"unexpected\":0,")));
    assertThrows(
        IllegalArgumentException.class,
        () -> MarginCapacitySnapshotCodec.decode(replaceOnce(source, accountField + ",", "")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarginCapacitySnapshotCodec.decode(
                replaceOnce(source, accountField, accountField + "," + accountField)));
    assertThrows(
        IllegalArgumentException.class,
        () -> MarginCapacitySnapshotCodec.decode(replaceOnce(source, ",", ", ")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarginCapacitySnapshotCodec.decode(
                replaceOnce(
                    source,
                    "{\"schema_version\":1,\"canonical_encoding_version\":1",
                    "{\"canonical_encoding_version\":1,\"schema_version\":1")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarginCapacitySnapshotCodec.decode(
                replaceOnce(
                    source,
                    "\"account_id\":\"acct-margin-codec\"",
                    "\"account_id\":\"acct-margin\\u002dcodec\"")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarginCapacitySnapshotCodec.decode(
                replaceOnce(
                    source,
                    "\"account_id\":\"acct-margin-codec\"",
                    "\"account_id\":\"acct-margin-codec中\"")));
  }

  @Test
  void rejectsTotalHashSchemaAndNullableCouplingTampering() throws IOException {
    String source = loadText();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarginCapacitySnapshotCodec.decode(
                replaceOnce(
                    source, "\"total_held_minor_units\":1000", "\"total_held_minor_units\":1001")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarginCapacitySnapshotCodec.decode(
                replaceOnce(source, "\"state_hash\":\"629e", "\"state_hash\":\"529e")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarginCapacitySnapshotCodec.decode(
                replaceOnce(source, "\"schema_version\":1", "\"schema_version\":2")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarginCapacitySnapshotCodec.decode(
                replaceOnce(source, "\"settlement_tick\":null", "\"settlement_tick\":7")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarginCapacitySnapshotCodec.decode(
                replaceOnce(
                    source,
                    "\"settle_command_id\":\"command-settle-b\"",
                    "\"settle_command_id\":null")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarginCapacitySnapshotCodec.decode(
                replaceOnce(source, "\"status\":\"HELD\"", "\"status\":\"held\"")));
  }

  @Test
  void rejectsOversizedInputBeforeParsing() {
    char[] oversized = new char[MAX_JSON_CHARS + 1];
    Arrays.fill(oversized, ' ');
    assertThrows(
        IllegalArgumentException.class,
        () -> MarginCapacitySnapshotCodec.decode(new String(oversized)));
  }

  @Test
  void roundTripsJavaLongBoundaries() {
    MarginCapacityEntryV1 maximum =
        new MarginCapacityEntryV1(
            "reservation-max",
            "order-max",
            "eq.margin",
            Money.ofMinorUnits(Long.MAX_VALUE),
            Long.MAX_VALUE,
            Long.MAX_VALUE,
            MarginCapacityEntryStatusV1.HELD,
            Money.zero(),
            Money.zero(),
            null,
            0L,
            "command-max",
            null);
    MarginCapacitySnapshotV1 snapshot =
        new MarginCapacitySnapshotV1(
            "acct-margin-codec",
            new GenerationId("0000000042"),
            "stock-risk-retail-2x-v1",
            POLICY_HASH,
            Collections.singletonList(maximum),
            Money.ofMinorUnits(Long.MAX_VALUE));

    String encoded = MarginCapacitySnapshotCodec.encode(snapshot);
    MarginCapacitySnapshotV1 decoded = MarginCapacitySnapshotCodec.decode(encoded);

    assertEquals(snapshot.stateHash(), decoded.stateHash());
    assertEquals(Long.MAX_VALUE, decoded.entries().get(0).createdTick());
    assertEquals(Long.MAX_VALUE, decoded.entries().get(0).amount().minorUnits());
  }

  @Test
  void roundTripsHeldEntryWithPartiallyReleasedCapacity() {
    MarginCapacityEntryV1 partial =
        new MarginCapacityEntryV1(
            "reservation-partial",
            "order-partial",
            "eq.margin",
            Money.ofMinorUnits(1_000L),
            1L,
            1L,
            MarginCapacityEntryStatusV1.HELD,
            Money.zero(),
            Money.ofMinorUnits(400L),
            null,
            0L,
            "command-partial",
            null);
    MarginCapacitySnapshotV1 snapshot =
        new MarginCapacitySnapshotV1(
            "acct-margin-codec",
            new GenerationId("0000000042"),
            "stock-risk-retail-2x-v1",
            POLICY_HASH,
            Collections.singletonList(partial),
            Money.ofMinorUnits(600L));

    MarginCapacitySnapshotV1 decoded =
        MarginCapacitySnapshotCodec.decode(MarginCapacitySnapshotCodec.encode(snapshot));

    assertEquals(snapshot.stateHash(), decoded.stateHash());
    assertEquals(600L, decoded.totalHeld().minorUnits());
    assertEquals(1_000L, decoded.entries().get(0).amount().minorUnits());
    assertEquals(400L, decoded.entries().get(0).releasedAmount().minorUnits());
  }

  private static String loadText() throws IOException {
    return new String(Files.readAllBytes(Paths.get(FIXTURE)), StandardCharsets.UTF_8)
        .replaceFirst("\\s+$", "");
  }

  private static String replaceOnce(String source, String target, String replacement) {
    int index = source.indexOf(target);
    if (index < 0) {
      throw new IllegalArgumentException("test fixture target is missing: " + target);
    }
    return source.substring(0, index) + replacement + source.substring(index + target.length());
  }
}
