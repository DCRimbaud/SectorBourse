/*
 * 职责：把公开公司目录候选投影请求转发给无状态 Rust ABI64 typed 操作并映射回目录条目。
 * 边界：只映射原始目录/身份、校验编号列表和按编号映射，不执行过滤、身份推导或排序。
 * 失败语义：Rust 拒绝或畸形协议 fail-closed，禁止回退到 Java 候选算法。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogOriginV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbCompanyCatalogCandidateCatalogEntryRequestV1T;
import sxb.protocol.SxbCompanyCatalogCandidateCatalogOriginRequestV1T;
import sxb.protocol.SxbCompanyCatalogCandidateIdentityRequestV1T;
import sxb.protocol.SxbOp064ProjectCompanyCatalogCandidatesRequestV1T;
import sxb.protocol.SxbOp064ProjectCompanyCatalogCandidatesResultV1T;

/** 公开公司目录候选的 Starsector Rust 投影。 */
final class StarsectorCompanyCatalogCandidateProjectionV1 {
  static final StarsectorCompanyCatalogCandidateProjectionV1 INSTANCE =
      new StarsectorCompanyCatalogCandidateProjectionV1(
          StarsectorCompanyCatalogCandidateProjectionV1::invokeTyped);

  private final Function<
          SxbOp064ProjectCompanyCatalogCandidatesRequestV1T,
          SxbOp064ProjectCompanyCatalogCandidatesResultV1T>
      nativeCall;

  StarsectorCompanyCatalogCandidateProjectionV1(
      Function<
              SxbOp064ProjectCompanyCatalogCandidatesRequestV1T,
              SxbOp064ProjectCompanyCatalogCandidatesResultV1T>
          nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  List<CompanyCatalogEntryV1> project(
      CompanyCatalogV1 catalog, Collection<CompanyIdentityV1> identities) {
    Objects.requireNonNull(catalog, "catalog");
    Objects.requireNonNull(identities, "identities");
    if (catalog.entries().isEmpty()) {
      return Collections.emptyList();
    }
    SxbOp064ProjectCompanyCatalogCandidatesRequestV1T request = request(catalog, identities);
    SxbOp064ProjectCompanyCatalogCandidatesResultV1T response = nativeCall.apply(request);
    List<String> companyIds = validateIds(response == null ? null : response.getCompanyIds());
    List<CompanyCatalogEntryV1> result = new ArrayList<CompanyCatalogEntryV1>(companyIds.size());
    for (String companyId : companyIds) {
      Optional<CompanyCatalogEntryV1> entry = catalog.findByCompanyId(companyId);
      if (!entry.isPresent()) {
        throw new IllegalStateException(
            "candidate projection returned unknown company " + companyId);
      }
      result.add(entry.get());
    }
    return Collections.unmodifiableList(result);
  }

  static SxbOp064ProjectCompanyCatalogCandidatesRequestV1T request(
      CompanyCatalogV1 catalog, Collection<CompanyIdentityV1> identities) {
    SxbCompanyCatalogCandidateCatalogEntryRequestV1T[] entries =
        new SxbCompanyCatalogCandidateCatalogEntryRequestV1T[catalog.entries().size()];
    int index = 0;
    for (CompanyCatalogEntryV1 entry : catalog.entries()) {
      SxbCompanyCatalogCandidateCatalogEntryRequestV1T target =
          new SxbCompanyCatalogCandidateCatalogEntryRequestV1T();
      target.setCompanyId(entry.companyId());
      target.setProfileId(entry.profileId());
      target.setSourceModId(entry.sourceModId());
      target.setFactionId(entry.factionId());
      target.setCategoryId(entry.categoryId());
      target.setRuntimeState(entry.runtimeState());
      entries[index++] = target;
    }
    SxbCompanyCatalogCandidateIdentityRequestV1T[] identityValues =
        new SxbCompanyCatalogCandidateIdentityRequestV1T[identities.size()];
    index = 0;
    for (CompanyIdentityV1 identity : identities) {
      SxbCompanyCatalogCandidateIdentityRequestV1T target =
          new SxbCompanyCatalogCandidateIdentityRequestV1T();
      target.setCompanyId(identity.companyId());
      target.setAggregationKind(identity.aggregationKind().name());
      target.setFactionId(identity.factionId());
      target.setNormalizedSector(identity.normalizedSector());
      target.setIndependentMarketId(identity.independentMarketId().orElse(null));
      if (identity.catalogOrigin().isPresent()) {
        CompanyCatalogOriginV1 origin = identity.catalogOrigin().get();
        SxbCompanyCatalogCandidateCatalogOriginRequestV1T originTarget =
            new SxbCompanyCatalogCandidateCatalogOriginRequestV1T();
        originTarget.setSourceModId(origin.sourceModId());
        originTarget.setFactionId(origin.factionId());
        originTarget.setCategoryId(origin.categoryId());
        originTarget.setProfileId(origin.profileId());
        target.setCatalogOrigin(originTarget);
      }
      identityValues[index++] = target;
    }
    SxbOp064ProjectCompanyCatalogCandidatesRequestV1T request =
        new SxbOp064ProjectCompanyCatalogCandidatesRequestV1T();
    request.setCatalogEntries(entries);
    request.setIdentities(identityValues);
    return request;
  }

  static List<String> validateIds(String[] ids) {
    if (ids == null) {
      throw new IllegalStateException("candidate projection companyIds are missing");
    }
    List<String> result = new ArrayList<String>(ids.length);
    Set<String> unique = new LinkedHashSet<String>();
    for (String value : ids) {
      if (value == null || value.isEmpty() || !unique.add(value)) {
        throw new IllegalStateException("candidate projection returned invalid company ids");
      }
      result.add(value);
    }
    return Collections.unmodifiableList(result);
  }

  private static SxbOp064ProjectCompanyCatalogCandidatesResultV1T invokeTyped(
      SxbOp064ProjectCompanyCatalogCandidatesRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.PROJECT_COMPANY_CATALOG_CANDIDATES,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "company-catalog-candidates:"
                + request.getCatalogEntries().length
                + ":"
                + request.getIdentities().length);
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PROJECTED);
    return GeneratedLiveOperationBindingsV1.requireResultOp064(response);
  }
}
