/*
 * 测试职责：验证公司生命周期 typed camelCase 命令回执、只读读取、顶层 hash 核对与 committed 恢复信封。
 * 边界：只使用注入传输和不可变快照 DTO，不加载原生库、不解析规范快照文本、不访问存档。
 * 失败语义：wire 字段漂移或 Rust 返回的 snapshot stateHash 与顶层 hash 不一致时必须整体失败。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;

class LiveRuntimeClientV1CompanyLifecycleTest {
  private static final String HASH =
      "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
  private static final String NEXT_HASH =
      "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

  @Test
  void companyLifecycleCommandParsesSnapshotAndAdvancesObservation() {
    CompanyLifecycleSnapshotV1 expected = CompanyLifecycleSnapshotV1.empty();
    String snapshotWire =
        LiveRuntimeClientV1.JsonWrite.write(
            LiveRuntimeClientV1.companyLifecycleSnapshotWireV1(expected));
    String snapshotHash = expected.stateHash();
    CompanyLifecycleTransport transport = new CompanyLifecycleTransport(snapshotWire, snapshotHash);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize(initializedResponse(), transport);

    LiveRuntimeClientV1.CompanyLifecycleCommandResultV1 result =
        client.companyLifecycleCommand(
            "OBSERVE", Collections.singletonMap("catalogJson", "{\"entries\":[]}"));

    assertEquals("APPLIED", result.status());
    assertNull(result.reasonCode());
    assertTrue(result.eventKeys().isEmpty());
    assertEquals(expected, result.snapshot());
    assertEquals(snapshotHash, result.snapshotStateHash());
    assertEquals(1L, result.observation().sequence());
    assertTrue(transport.lastCommandRequest.contains("\"expectedSequence\":0"));
    assertTrue(transport.lastCommandRequest.contains("\"kind\":\"OBSERVE\""));
    assertTrue(transport.lastCommandRequest.contains("\"catalogJson\":\"{\\\"entries\\\":[]}\""));

    LiveRuntimeClientV1.CompanyLifecycleSnapshotResultV1 snapshot =
        client.readCompanyLifecycleSnapshot(1L).orElseThrow(AssertionError::new);
    assertEquals(expected, snapshot.snapshot());
    assertEquals(snapshotHash, snapshot.stateHash());
  }

  @Test
  void companyLifecycleCommandRejectsTopLevelStateHashMismatch() {
    CompanyLifecycleSnapshotV1 expected = CompanyLifecycleSnapshotV1.empty();
    java.util.Map<String, Object> wire =
        LiveRuntimeClientV1.companyLifecycleSnapshotWireV1(expected);
    wire.put("stateHash", "f".repeat(64));
    CompanyLifecycleTransport transport =
        new CompanyLifecycleTransport(
            LiveRuntimeClientV1.JsonWrite.write(wire), expected.stateHash());
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize(initializedResponse(), transport);

    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            client.companyLifecycleCommand(
                "OBSERVE", Collections.singletonMap("catalogJson", "{\"entries\":[]}")));
  }

  @Test
  void companyLifecycleInstallSendsTypedCamelCaseSnapshotObject() {
    CompanyLifecycleSnapshotV1 expected = CompanyLifecycleSnapshotV1.empty();
    String snapshotWire =
        LiveRuntimeClientV1.JsonWrite.write(
            LiveRuntimeClientV1.companyLifecycleSnapshotWireV1(expected));
    CompanyLifecycleTransport transport =
        new CompanyLifecycleTransport(snapshotWire, expected.stateHash());
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize(initializedResponse(), transport);

    new StarsectorCompanyLifecycleAuthorityV1(client)
        .installSnapshot(expected, CompanyCatalogV1.empty());

    assertTrue(transport.lastCommandRequest.contains("\"kind\":\"INSTALL_SNAPSHOT\""));
    assertTrue(transport.lastCommandRequest.contains("\"snapshot\":{"));
    assertTrue(transport.lastCommandRequest.contains("\"schemaVersion\":1"));
    assertTrue(
        transport.lastCommandRequest.contains("\"stateHash\":\"" + expected.stateHash() + "\""));
    assertFalse(transport.lastCommandRequest.contains("\"snapshotJson\""));
    assertTrue(transport.lastCommandRequest.contains("\"catalogJson\":\"{\\\"entries\\\":[]}\""));
  }

  @Test
  void committedRestorePreservesOpaqueCompanyLifecyclePayload() {
    String opaqueLifecycleJson = "{}";
    String catalogJson = "{\"entries\":[]}";
    CompanyLifecycleTransport transport = new CompanyLifecycleTransport(opaqueLifecycleJson, HASH);
    String core = "{\"schema_version\":1,\"state_hash\":\"" + HASH + "\"}";

    LiveRuntimeClientV1.restoreCommitted(
        core, null, null, null, null, opaqueLifecycleJson, catalogJson, transport);

    assertTrue(transport.restoreRequest.startsWith("{\"committedSnapshotVersion\":1"));
    assertTrue(transport.restoreRequest.contains("\"companyLifecycleJson\":"));
    assertTrue(transport.restoreRequest.contains("\"companyCatalogJson\":"));
  }

  private static String initializedResponse() {
    return "{\"status\":\"INITIALIZED\",\"diagnosticCode\":null,\"diagnostic\":null,"
        + "\"handleId\":7,\"sequence\":0,\"generation\":\"0000000001\","
        + "\"dayId\":1,\"tick\":0,\"ledgerTick\":0,\"stateHash\":\""
        + HASH
        + "\",\"result\":null,\"snapshotJson\":null}";
  }

  private static final class CompanyLifecycleTransport implements LiveRuntimeClientV1.Transport {
    private final String snapshotWire;
    private final String snapshotHash;
    private String lastCommandRequest;
    private String restoreRequest;
    private long sequence;
    private String stateHash = HASH;

    private CompanyLifecycleTransport(String snapshotWire, String snapshotHash) {
      this.snapshotWire = snapshotWire;
      this.snapshotHash = snapshotHash;
    }

    @Override
    public String initialize(String requestJson) {
      return initializedResponse();
    }

    @Override
    public String restore(String requestJson) {
      restoreRequest = requestJson;
      return observationResponse("RESTORED", null, null);
    }

    @Override
    public String companyLifecycleCommand(long handleId, String requestJson) {
      lastCommandRequest = requestJson;
      sequence = 1L;
      stateHash = NEXT_HASH;
      String result =
          "{\"status\":\"APPLIED\",\"reasonCode\":null,\"eventKeys\":[],"
              + "\"snapshot\":"
              + snapshotWire
              + ",\"snapshotStateHash\":\""
              + snapshotHash
              + "\",\"candidateId\":null}";
      return observationResponse("COMPANY_LIFECYCLE_RESULT", result, null);
    }

    @Override
    public String readCompanyLifecycleSnapshot(long handleId, String requestJson) {
      String result = "{\"snapshot\":" + snapshotWire + ",\"stateHash\":\"" + snapshotHash + "\"}";
      return observationResponse("COMPANY_LIFECYCLE_SNAPSHOT", result, null);
    }

    private String observationResponse(String status, String result, String snapshot) {
      return "{\"status\":\""
          + status
          + "\",\"diagnosticCode\":null,\"diagnostic\":null,\"handleId\":7,"
          + "\"sequence\":"
          + sequence
          + ",\"generation\":\"0000000001\",\"dayId\":1,\"tick\":0,\"ledgerTick\":0,"
          + "\"stateHash\":\""
          + stateHash
          + "\",\"result\":"
          + (result == null ? "null" : result)
          + ",\"snapshotJson\":"
          + (snapshot == null ? "null" : snapshot)
          + "}";
    }

    @Override
    public String preview(long handleId, String requestJson) {
      throw new UnsupportedOperationException("preview is not used");
    }

    @Override
    public String submit(long handleId, String requestJson) {
      throw new UnsupportedOperationException("submit is not used");
    }

    @Override
    public String cancel(long handleId, String requestJson) {
      throw new UnsupportedOperationException("cancel is not used");
    }

    @Override
    public String readView(long handleId, String requestJson) {
      throw new UnsupportedOperationException("view is not used");
    }

    @Override
    public String readRisk(long handleId, String requestJson) {
      throw new UnsupportedOperationException("risk is not used");
    }

    @Override
    public String accountSnapshot(long handleId, String requestJson) {
      throw new UnsupportedOperationException("account snapshot is not used");
    }

    @Override
    public String orderSnapshot(long handleId, String requestJson) {
      throw new UnsupportedOperationException("order snapshot is not used");
    }

    @Override
    public String snapshot(long handleId) {
      throw new UnsupportedOperationException("snapshot is not used");
    }

    @Override
    public String close(long handleId) {
      throw new UnsupportedOperationException("close is not used");
    }
  }
}
