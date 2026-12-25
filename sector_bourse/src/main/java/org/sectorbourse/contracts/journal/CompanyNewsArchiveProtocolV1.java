/*
 * 职责：构造 ABI153 typed 请求并校验统一响应封装，供档案 DTO 薄映射复用。
 * 边界：只处理协议字段存在性与稳定错误映射，不排序、不分组、不计算范围、页码或哈希。
 */
package org.sectorbourse.contracts.journal;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbCompanyNewsArchiveEntryRequestV1T;
import sxb.protocol.SxbOp153ProjectCompanyNewsArchiveRequestV1T;
import sxb.protocol.SxbOp153ProjectCompanyNewsArchiveResultV1T;

/** ABI153 公司历史新闻档案投影的包内协议适配。 */
final class CompanyNewsArchiveProtocolV1 {
  static final String PROJECT_ENTRY = "PROJECT_ENTRY";
  static final String PROJECT_ARCHIVE = "PROJECT_ARCHIVE";
  static final String PROJECT_COMPANY_ENTRIES = "PROJECT_COMPANY_ENTRIES";
  static final String PROJECT_PAGE = "PROJECT_PAGE";

  private CompanyNewsArchiveProtocolV1() {}

  static SxbOp153ProjectCompanyNewsArchiveRequestV1T request(String kind) {
    SxbOp153ProjectCompanyNewsArchiveRequestV1T request =
        new SxbOp153ProjectCompanyNewsArchiveRequestV1T();
    request.setSchemaVersion(1L);
    request.setKind(Objects.requireNonNull(kind, "kind"));
    request.setEntries(new SxbCompanyNewsArchiveEntryRequestV1T[0]);
    request.setCompanyId("");
    return request;
  }

  static SxbCompanyNewsArchiveEntryRequestV1T candidate(
      String companyId,
      Optional<String> marketId,
      long gameDay,
      long tick,
      CompanyNewsArchiveEntryV1.KindV1 kind,
      String sourceId,
      String sourceHash,
      Optional<org.sectorbourse.contracts.participant.PublicMarketSignalKindV1> signalKind,
      OptionalLong effectivePressureDeltaBps,
      Optional<org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1> lifecycleReason) {
    SxbCompanyNewsArchiveEntryRequestV1T candidate = new SxbCompanyNewsArchiveEntryRequestV1T();
    candidate.setCompanyId(Objects.requireNonNull(companyId, "companyId"));
    candidate.setMarketId(Objects.requireNonNull(marketId, "marketId").orElse(""));
    candidate.setGameDay(gameDay);
    candidate.setTick(tick);
    candidate.setKind(Objects.requireNonNull(kind, "kind").name());
    candidate.setSourceId(Objects.requireNonNull(sourceId, "sourceId"));
    candidate.setSourceHash(Objects.requireNonNull(sourceHash, "sourceHash"));
    candidate.setSignalKind(
        Objects.requireNonNull(signalKind, "signalKind").map(Enum::name).orElse(""));
    Objects.requireNonNull(effectivePressureDeltaBps, "effectivePressureDeltaBps");
    candidate.setHasEffectivePressureDeltaBps(effectivePressureDeltaBps.isPresent());
    candidate.setEffectivePressureDeltaBps(
        effectivePressureDeltaBps.isPresent() ? effectivePressureDeltaBps.getAsLong() : 0L);
    candidate.setLifecycleReason(
        Objects.requireNonNull(lifecycleReason, "lifecycleReason").map(Enum::name).orElse(""));
    return candidate;
  }

  static SxbOp153ProjectCompanyNewsArchiveRequestV1T archiveRequest(
      String kind, List<CompanyNewsArchiveEntryV1> entries) {
    Objects.requireNonNull(entries, "entries");
    SxbOp153ProjectCompanyNewsArchiveRequestV1T request = request(kind);
    SxbCompanyNewsArchiveEntryRequestV1T[] encoded =
        new SxbCompanyNewsArchiveEntryRequestV1T[entries.size()];
    for (int index = 0; index < encoded.length; index++) {
      CompanyNewsArchiveEntryV1 entry = Objects.requireNonNull(entries.get(index), "archive entry");
      encoded[index] = entry.encodeCandidate();
    }
    request.setEntries(encoded);
    return request;
  }

  static SxbOp153ProjectCompanyNewsArchiveResultV1T invoke(
      SxbOp153ProjectCompanyNewsArchiveRequestV1T request) {
    ResponseEnvelopeV1T response = CompanyNewsArchiveTransportV1.invoke(request);
    if (response == null) {
      throw new IllegalStateException("company news archive response is missing");
    }
    int status = response.getStatus();
    if (status == LiveStatus.INVALID_INPUT) {
      String diagnostic = response.getDiagnosticCode();
      throw new IllegalArgumentException(
          diagnostic == null || diagnostic.trim().isEmpty()
              ? "SXB-COMPANY-NEWS-ARCHIVE-INPUT"
              : diagnostic);
    }
    if (status != LiveStatus.PROJECTED || response.getDiagnosticCode() != null) {
      throw new IllegalStateException(
          "company news archive returned unexpected status "
              + LiveStatus.name(status)
              + ": "
              + Objects.toString(response.getDiagnosticCode(), ""));
    }
    return GeneratedLiveOperationBindingsV1.requireResultOp153(response);
  }
}
