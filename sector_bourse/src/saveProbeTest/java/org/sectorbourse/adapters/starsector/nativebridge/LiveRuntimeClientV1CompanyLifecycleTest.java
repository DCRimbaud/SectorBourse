/*
 * 测试职责：验证公司生命周期命令、快照读取与 committed 恢复信封在 Java 传输层的严格解析。
 * 边界：只使用注入传输和值型快照，不加载原生库、不访问游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.CompanyLifecycleSnapshotCodec;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;

class LiveRuntimeClientV1CompanyLifecycleTest {
  private static final String HASH =
      "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
  private static final String NEXT_HASH =
      "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

  @Test
  void companyLifecycleCommandParsesSnapshotAndAdvancesObservation() {
    String snapshotJson = CompanyLifecycleSnapshotCodec.encode(CompanyLifecycleSnapshotV1.empty());
    String snapshotHash = CompanyLifecycleSnapshotV1.empty().stateHash();
    CompanyLifecycleTransport transport = new CompanyLifecycleTransport(snapshotJson, snapshotHash);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize(initializedResponse(), transport);

    LiveRuntimeClientV1.CompanyLifecycleCommandResultV1 result =
        client.companyLifecycleCommand(
            "OBSERVE", Collections.singletonMap("catalogJson", "{\"entries\":[]}"));

    assertEquals("APPLIED", result.status());
    assertNull(result.reasonCode());
    assertTrue(result.eventKeys().isEmpty());
    assertEquals(snapshotJson, result.snapshotJson());
    assertEquals(snapshotHash, result.snapshotStateHash());
    assertEquals(1L, result.observation().sequence());
    assertTrue(transport.lastCommandRequest.contains("\"expectedSequence\":0"));
    assertTrue(transport.lastCommandRequest.contains("\"kind\":\"OBSERVE\""));
    assertTrue(transport.lastCommandRequest.contains("\"catalogJson\":\"{\\\"entries\\\":[]}\""));

    LiveRuntimeClientV1.CompanyLifecycleSnapshotResultV1 snapshot =
        client.readCompanyLifecycleSnapshot(1L).orElseThrow(AssertionError::new);
    assertEquals(snapshotJson, snapshot.snapshotJson());
    assertEquals(snapshotHash, snapshot.stateHash());
  }

  @Test
  void committedRestoreEmbedsCompanyLifecycleAsSingleCanonicalEnvelope() {
    String snapshotJson = CompanyLifecycleSnapshotCodec.encode(CompanyLifecycleSnapshotV1.empty());
    String catalogJson = "{\"entries\":[]}";
    CompanyLifecycleTransport transport = new CompanyLifecycleTransport(snapshotJson, HASH);
    String core = "{\"schema_version\":1,\"state_hash\":\"" + HASH + "\"}";

    LiveRuntimeClientV1.restoreCommitted(
        core, null, null, null, null, snapshotJson, catalogJson, transport);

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
    private final String snapshotJson;
    private final String snapshotHash;
    private String lastCommandRequest;
    private String restoreRequest;
    private long sequence;
    private String stateHash = HASH;

    private CompanyLifecycleTransport(String snapshotJson, String snapshotHash) {
      this.snapshotJson = snapshotJson;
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
              + "\"snapshotJson\":"
              + LiveRuntimeClientV1.JsonWrite.write(snapshotJson)
              + ",\"snapshotStateHash\":\""
              + snapshotHash
              + "\",\"candidateId\":null}";
      return observationResponse("COMPANY_LIFECYCLE_RESULT", result, null);
    }

    @Override
    public String readCompanyLifecycleSnapshot(long handleId, String requestJson) {
      String result =
          "{\"snapshotJson\":"
              + LiveRuntimeClientV1.JsonWrite.write(snapshotJson)
              + ",\"stateHash\":\""
              + snapshotHash
              + "\"}";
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
    public String setQuotes(long handleId, String requestJson) {
      throw new UnsupportedOperationException("quotes are not used");
    }

    @Override
    public String advanceTick(long handleId, String requestJson) {
      throw new UnsupportedOperationException("tick is not used");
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
