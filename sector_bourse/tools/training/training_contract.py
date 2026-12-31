"""Shared offline training schema and independent parameter-domain contracts."""

from __future__ import annotations

from dataclasses import dataclass
import hashlib
import json
from typing import Any, Dict, Sequence, Tuple

MANIFEST_SCHEMA_VERSION = 3
TRAINING_CONTRACT_VERSION = "sector-bourse-training-contract-v3"
# 训练样本的价格标签由市场内核确定性生成。版本必须与每个观察文件的
# `marketModelVersion` 一致，禁止把旧内核的高频回弹样本与新版多周期样本混训。
MARKET_MODEL_VERSION = "market-wave-v2"

DEFAULT_HORIZONS: Tuple[int, ...] = (
    1,
    2,
    3,
    5,
    10,
    20,
    40,
    60,
    90,
    120,
    180,
    240,
    365,
)


@dataclass(frozen=True)
class ParameterDomainContract:
    """One independently versioned trainable parameter domain or policy contract."""

    domain_id: str
    owner: str
    trainable: bool
    source_dataset: str
    required_columns: Tuple[str, ...]
    horizons: Tuple[int, ...]
    acceptance: str
    compatibility: str
    prerequisite_domains: Tuple[str, ...] = ()

    def as_dict(self) -> Dict[str, Any]:
        return {
            "domainId": self.domain_id,
            "owner": self.owner,
            "trainable": self.trainable,
            "sourceDataset": self.source_dataset,
            "requiredColumns": list(self.required_columns),
            "horizons": list(self.horizons),
            "acceptance": self.acceptance,
            "compatibility": self.compatibility,
            "prerequisiteDomains": list(self.prerequisite_domains),
            "requiredRegistryFields": [
                "modelId",
                "modelVersion",
                "parameterSetSha256",
                "datasetManifestSha256",
                "labelHorizons",
                "trainRange",
                "validationRange",
                "testRange",
                "purgeDays",
                "embargoDays",
                "costModelVersion",
                "baselineComparison",
                "applicableRegimes",
                "failureScope",
                "rustLoadSchema",
                "releaseStatus",
            ],
        }


PARAMETER_DOMAINS: Tuple[ParameterDomainContract, ...] = (
    ParameterDomainContract(
        domain_id="signal_weights",
        owner="public-signal",
        trainable=True,
        source_dataset="market-dataset-v1",
        required_columns=(
            "signalCount",
            "signalEffectivePressureSum",
            "signalPositiveCount",
            "signalNegativeCount",
            "signalAttentionSum",
            "signalLiquiditySum",
            "attentionPpm",
            "liquidityStressPpm",
        ),
        horizons=(1, 2, 3, 5, 10, 20),
        acceptance="1/5/20-day direction, magnitude, expiry decay, and multi-seed stability",
        compatibility="source-weight schema can change only with an explicit versioned migration",
    ),
    ParameterDomainContract(
        domain_id="price_response_decay",
        owner="market-core",
        trainable=True,
        source_dataset="market-dataset-v1",
        required_columns=(
            "permanentImpactBps",
            "inventoryPressureBps",
            "inventoryPressureCapBps",
            "signalEffectivePressureSum",
            "externalFlowPressureBps",
            "retailActivityDeltaPpm",
            "institutionActivityDeltaPpm",
            "factionActivityDeltaPpm",
            "retailParticipationPpm",
            "institutionParticipationPpm",
            "factionParticipationPpm",
        ),
        horizons=DEFAULT_HORIZONS,
        acceptance="pressure response, cumulated impulse, peak day, half-life, and regime stability",
        compatibility="fixed-point coefficients and tick semantics are versioned with market model",
    ),
    ParameterDomainContract(
        domain_id="liquidity_execution",
        owner="market-execution",
        trainable=True,
        source_dataset="market-dataset-v1",
        required_columns=(
            "spreadBps",
            "effectiveSpreadBps",
            "lotSizeUnits",
            "baseVolumeAtOpenUnits",
            "tickBudgetUnits",
            "dailyPlayerBudgetUnits",
            "dailyPlayerConsumedUnits",
            "permanentImpactBps",
            "inventoryPressureBps",
            "inventoryPressureCapBps",
        ),
        horizons=(1, 2, 3, 5, 10, 20, 40, 60),
        acceptance="small/large order impact, partial fill, exit cost, and cross-day reversion",
        compatibility="execution and legacy v1 linear semantics must remain explicitly separable",
    ),
    ParameterDomainContract(
        domain_id="company_disruption_valuation",
        owner="corporate-valuation",
        trainable=True,
        source_dataset="company-disruption-observation-v1",
        required_columns=(
            "monthlyOperatingIncomeRaw",
            "remainingDisruptionDays",
            "elapsedObservationDays",
            "permanentDamageCostRaw",
            "restartCostRaw",
            "cleanMarkRaw",
        ),
        horizons=(1, 5, 20, 60, 120),
        acceptance="1/60/120-day loss, recovery/extension delta, permanent damage, and restart cost",
        compatibility="missing evidence remains unavailable; market-only CSV must fail closed",
    ),
    ParameterDomainContract(
        domain_id="director_forecast",
        owner="trading-director",
        trainable=True,
        source_dataset="frozen-underlying-features-v1",
        required_columns=(),
        horizons=DEFAULT_HORIZONS,
        acceptance="walk-forward MAE/RMSE, balanced direction, drawdown, turnover, and after-cost return",
        compatibility="diagnostic only until the four underlying domains are frozen and hashed",
        prerequisite_domains=(
            "signal_weights",
            "price_response_decay",
            "liquidity_execution",
            "company_disruption_valuation",
        ),
    ),
    ParameterDomainContract(
        domain_id="director_policy",
        owner="trading-director",
        trainable=False,
        source_dataset="runtime-committed-state-v1",
        required_columns=(),
        horizons=(1, 2, 3, 5, 7, 10, 20, 40, 60, 90, 120, 180, 240, 365),
        acceptance="FAIR and ORACLE snapshots close field-by-field and fail closed when stale",
        compatibility="policy is not trained on market rules; it only consumes frozen model outputs",
        prerequisite_domains=("director_forecast",),
    ),
)


def domain_by_id(domain_id: str) -> ParameterDomainContract:
    for domain in PARAMETER_DOMAINS:
        if domain.domain_id == domain_id:
            return domain
    raise KeyError(f"unknown parameter domain: {domain_id}")


def parameter_domain_contracts() -> list[Dict[str, Any]]:
    return [domain.as_dict() for domain in PARAMETER_DOMAINS]


def contract_sha256() -> str:
    payload = {
        "version": TRAINING_CONTRACT_VERSION,
        "domains": parameter_domain_contracts(),
    }
    encoded = json.dumps(payload, sort_keys=True, separators=(",", ":")).encode("utf-8")
    return hashlib.sha256(encoded).hexdigest()


def dataset_schema(
    horizons: Sequence[int],
    core_columns: Sequence[str],
    participant_columns: Sequence[str],
    signal_columns: Sequence[str],
    fundamental_columns: Sequence[str],
    derived_columns: Sequence[str],
    window_days: int,
    window_stride_days: int,
) -> Dict[str, Any]:
    checked_horizons = sorted(set(int(value) for value in horizons))
    return {
        "datasetId": "market-dataset-v1",
        "sourceSchemaVersion": 1,
        "marketModelVersion": MARKET_MODEL_VERSION,
        "manifestSchemaVersion": MANIFEST_SCHEMA_VERSION,
        "trainingContractVersion": TRAINING_CONTRACT_VERSION,
        "identityColumns": ["generationId", "instrumentId", "dayId"],
        "featureGroups": {
            "core": list(core_columns),
            "participant": list(participant_columns),
            "signal": list(signal_columns),
            "companyFundamental": list(fundamental_columns),
            "derived": list(derived_columns),
        },
        "windowPolicy": {
            "maxWindowDays": 366,
            "configuredWindowDays": window_days,
            "configuredStrideDays": window_stride_days,
            "missingDayPolicy": "stop-labels-without-fill",
        },
        "labelPolicy": {
            "returnUnit": "ppm",
            "targetDayOffset": checked_horizons,
            "maxHorizonDays": 365,
            "requiredPointsForMaxHorizon": 366,
            "classes": ["returnPpm", "maxDrawdownPpm", "targetDay"],
            "horizons": checked_horizons,
        },
    }
