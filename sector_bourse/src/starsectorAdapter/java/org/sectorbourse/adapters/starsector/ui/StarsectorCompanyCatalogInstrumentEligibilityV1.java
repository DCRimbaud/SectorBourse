/*
 * 职责：把公司目录条目与身份转发给无状态 Rust ABI75 typed 操作，并按身份缓存公开主体键。
 * 边界：只映射原始字段、校验生成结果和执行适配器缓存，不计算类别映射或分组键。
 * 失败语义：Rust 拒绝或畸形协议 fail-closed，禁止回退到 Java legacy/catalog 公式。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbCompanyCatalogInstrumentEligibilityCatalogEntryRequestV1T;
import sxb.protocol.SxbCompanyCatalogInstrumentEligibilityIdentityRequestV1T;
import sxb.protocol.SxbOp075ProjectCompanyCatalogEligibilityRequestV1T;
import sxb.protocol.SxbOp075ProjectCompanyCatalogEligibilityResultV1T;

/** 公司目录公开主体资格的 Starsector Rust 端口。 */
final class StarsectorCompanyCatalogInstrumentEligibilityV1 {
  private final SxbCompanyCatalogInstrumentEligibilityCatalogEntryRequestV1T[] catalogEntries;
  private final Function<SxbOp075ProjectCompanyCatalogEligibilityRequestV1T, TypedEligibilityV1>
      nativeCall;
  private final Map<CompanyIdentityV1, Optional<String>> cache =
      new HashMap<CompanyIdentityV1, Optional<String>>();

  StarsectorCompanyCatalogInstrumentEligibilityV1(CompanyCatalogV1 catalog) {
    this(catalog, StarsectorCompanyCatalogInstrumentEligibilityV1::invokeTyped);
  }

  StarsectorCompanyCatalogInstrumentEligibilityV1(
      CompanyCatalogV1 catalog,
      Function<SxbOp075ProjectCompanyCatalogEligibilityRequestV1T, TypedEligibilityV1> nativeCall) {
    Objects.requireNonNull(catalog, "catalog");
    this.catalogEntries = catalogEntries(catalog);
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  Optional<String> publicGroupKey(CompanyIdentityV1 identity) {
    Objects.requireNonNull(identity, "identity");
    Optional<String> cached = cache.get(identity);
    if (cached != null) {
      return cached;
    }
    SxbOp075ProjectCompanyCatalogEligibilityRequestV1T request = request(catalogEntries, identity);
    TypedEligibilityV1 response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("company catalog eligibility native call failed", failure);
    }
    Optional<String> projected = validate(response);
    cache.put(identity, projected);
    return projected;
  }

  static SxbCompanyCatalogInstrumentEligibilityCatalogEntryRequestV1T[] catalogEntries(
      CompanyCatalogV1 catalog) {
    Objects.requireNonNull(catalog, "catalog");
    SxbCompanyCatalogInstrumentEligibilityCatalogEntryRequestV1T[] result =
        new SxbCompanyCatalogInstrumentEligibilityCatalogEntryRequestV1T[catalog.entries().size()];
    int index = 0;
    for (CompanyCatalogEntryV1 entry : catalog.entries()) {
      SxbCompanyCatalogInstrumentEligibilityCatalogEntryRequestV1T target =
          new SxbCompanyCatalogInstrumentEligibilityCatalogEntryRequestV1T();
      target.setFactionId(entry.factionId());
      target.setCategoryId(entry.categoryId());
      target.setCompanyId(entry.companyId());
      result[index++] = target;
    }
    return result;
  }

  static SxbOp075ProjectCompanyCatalogEligibilityRequestV1T request(
      SxbCompanyCatalogInstrumentEligibilityCatalogEntryRequestV1T[] catalogEntries,
      CompanyIdentityV1 identity) {
    Objects.requireNonNull(catalogEntries, "catalogEntries");
    Objects.requireNonNull(identity, "identity");
    SxbCompanyCatalogInstrumentEligibilityIdentityRequestV1T identityTarget =
        new SxbCompanyCatalogInstrumentEligibilityIdentityRequestV1T();
    identityTarget.setCompanyId(identity.companyId());
    identityTarget.setFactionId(identity.factionId());
    identityTarget.setNormalizedSector(identity.normalizedSector());
    SxbOp075ProjectCompanyCatalogEligibilityRequestV1T request =
        new SxbOp075ProjectCompanyCatalogEligibilityRequestV1T();
    request.setCatalogEntries(catalogEntries);
    request.setIdentity(identityTarget);
    return request;
  }

  static Optional<String> validate(TypedEligibilityV1 response) {
    if (response == null || response.result == null) {
      throw new IllegalStateException("company catalog eligibility result is null");
    }
    String groupKey = response.result.getGroupKey();
    if (response.status == LiveStatus.ABSENT) {
      if (groupKey != null) {
        throw new IllegalStateException("company catalog eligibility absence payload is invalid");
      }
      return Optional.empty();
    }
    if (response.status != LiveStatus.PUBLIC || groupKey == null || groupKey.trim().isEmpty()) {
      throw new IllegalStateException("company catalog eligibility public payload is invalid");
    }
    return Optional.of(groupKey);
  }

  private static TypedEligibilityV1 invokeTyped(
      SxbOp075ProjectCompanyCatalogEligibilityRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.PROJECT_COMPANY_CATALOG_ELIGIBILITY,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "company-catalog-eligibility:"
                + request.getIdentity().getCompanyId()
                + ":"
                + request.getCatalogEntries().length);
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PUBLIC, LiveStatus.ABSENT);
    return new TypedEligibilityV1(
        response.getStatus(), GeneratedLiveOperationBindingsV1.requireResultOp075(response));
  }

  static final class TypedEligibilityV1 {
    private final int status;
    private final SxbOp075ProjectCompanyCatalogEligibilityResultV1T result;

    TypedEligibilityV1(int status, SxbOp075ProjectCompanyCatalogEligibilityResultV1T result) {
      this.status = status;
      this.result = result;
    }
  }
}
