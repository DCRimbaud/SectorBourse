"""Deterministic walk-forward splits with horizon-aware purge and embargo."""

from __future__ import annotations

from dataclasses import dataclass
import hashlib
from typing import Any, Dict, Iterable, List, Mapping, Sequence, Tuple


class TrainingSplitError(ValueError):
    """Raised when a requested time split would leak future labels or has no folds."""


@dataclass(frozen=True)
class FoldSpec:
    fold_index: int
    generation_id: str
    train_start: int
    train_end: int
    validation_start: int
    validation_end: int
    test_start: int
    test_end: int
    horizon_days: int
    purge_days: int
    embargo_days: int
    boundary_sha256: str
    max_train_days: int | None = None

    def as_dict(self) -> Dict[str, Any]:
        return {
            "foldIndex": self.fold_index,
            "generationId": self.generation_id,
            "trainStart": self.train_start,
            "trainEnd": self.train_end,
            "validationStart": self.validation_start,
            "validationEnd": self.validation_end,
            "testStart": self.test_start,
            "testEnd": self.test_end,
            "horizonDays": self.horizon_days,
            "purgeDays": self.purge_days,
            "embargoDays": self.embargo_days,
            "boundarySha256": self.boundary_sha256,
            "maxTrainDays": self.max_train_days,
        }


def _positive_int(value: int, label: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or value <= 0:
        raise TrainingSplitError(f"{label} must be a positive integer")
    return value


def _non_negative_int(value: int, label: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or value < 0:
        raise TrainingSplitError(f"{label} must be a non-negative integer")
    return value


def _boundary_digest(
    generation_id: str,
    train_start: int,
    train_end: int,
    validation_start: int,
    validation_end: int,
    test_start: int,
    test_end: int,
    horizon_days: int,
    purge_days: int,
    embargo_days: int,
) -> str:
    payload = (
        f"{generation_id}|{train_start}:{train_end}|"
        f"{validation_start}:{validation_end}|{test_start}:{test_end}|"
        f"h={horizon_days}|p={purge_days}|e={embargo_days}"
    ).encode("utf-8")
    return hashlib.sha256(payload).hexdigest()


def validate_fold_isolation(fold: FoldSpec) -> None:
    """Fail closed unless both boundaries leave the full label horizon plus embargo."""
    if fold.train_start > fold.train_end:
        raise TrainingSplitError("train range is empty")
    if fold.validation_start > fold.validation_end:
        raise TrainingSplitError("validation range is empty")
    if fold.test_start > fold.test_end:
        raise TrainingSplitError("test range is empty")
    if not (fold.train_end < fold.validation_start):
        raise TrainingSplitError("train range overlaps or reaches validation start")
    if not (fold.validation_end < fold.test_start):
        raise TrainingSplitError("validation range overlaps or reaches test start")
    if fold.purge_days < fold.horizon_days:
        raise TrainingSplitError("purgeDays must be at least horizonDays")
    if fold.train_end + fold.horizon_days + fold.embargo_days >= fold.validation_start:
        raise TrainingSplitError("train labels enter validation after embargo")
    if fold.validation_end + fold.horizon_days + fold.embargo_days >= fold.test_start:
        raise TrainingSplitError("validation labels enter test after embargo")


def walk_forward_folds(
    generation_days: Mapping[str, Sequence[int]],
    *,
    horizon_days: int,
    initial_train_days: int,
    validation_days: int,
    test_days: int,
    step_days: int | None = None,
    purge_days: int | None = None,
    embargo_days: int = 1,
    max_train_days: int | None = None,
) -> Tuple[FoldSpec, ...]:
    """Build expanding train, rolling validation, rolling test folds per generation."""
    horizon = _positive_int(horizon_days, "horizonDays")
    if horizon > 365:
        raise TrainingSplitError("horizonDays must be within 1..365")
    initial = _positive_int(initial_train_days, "initialTrainDays")
    validation = _positive_int(validation_days, "validationDays")
    test = _positive_int(test_days, "testDays")
    step = test if step_days is None else _positive_int(step_days, "stepDays")
    purge = horizon if purge_days is None else _positive_int(purge_days, "purgeDays")
    if purge < horizon:
        raise TrainingSplitError("purgeDays must be at least horizonDays")
    embargo = _non_negative_int(embargo_days, "embargoDays")
    if max_train_days is not None:
        max_train = _positive_int(max_train_days, "maxTrainDays")
        if max_train < initial:
            raise TrainingSplitError("maxTrainDays must be at least initialTrainDays")
    else:
        max_train = None
    if not generation_days:
        raise TrainingSplitError("at least one generation is required")

    gap = purge + embargo
    folds: List[FoldSpec] = []
    for generation_id in sorted(generation_days):
        raw_days = generation_days[generation_id]
        days = sorted(raw_days)
        if not days:
            continue
        if len(days) != len(set(days)):
            raise TrainingSplitError(
                f"generation {generation_id} contains duplicate dayId values"
            )
        for value in days:
            if isinstance(value, bool) or not isinstance(value, int) or value < 0:
                raise TrainingSplitError(
                    f"generation {generation_id} contains invalid dayId"
                )
        for previous, current in zip(days, days[1:]):
            if current != previous + 1:
                raise TrainingSplitError(
                    f"generation {generation_id} dayIds must be consecutive"
                )

        test_start_index = initial + gap + validation + gap
        fold_index = 0
        while test_start_index + test <= len(days):
            validation_start_index = test_start_index - gap - validation
            validation_end_index = test_start_index - gap - 1
            train_start_index = 0
            train_end_index = validation_start_index - gap - 1
            test_end_index = test_start_index + test - 1
            if train_end_index < initial - 1:
                raise TrainingSplitError("internal split boundary underflow")
            if max_train is not None:
                train_start_index = max(0, train_end_index - max_train + 1)

            train_start = days[train_start_index]
            train_end = days[train_end_index]
            validation_start = days[validation_start_index]
            validation_end = days[validation_end_index]
            test_start = days[test_start_index]
            test_end = days[test_end_index]
            fold = FoldSpec(
                fold_index=fold_index,
                generation_id=generation_id,
                train_start=train_start,
                train_end=train_end,
                validation_start=validation_start,
                validation_end=validation_end,
                test_start=test_start,
                test_end=test_end,
                horizon_days=horizon,
                purge_days=purge,
                embargo_days=embargo,
                max_train_days=max_train,
                boundary_sha256=_boundary_digest(
                    generation_id,
                    train_start,
                    train_end,
                    validation_start,
                    validation_end,
                    test_start,
                    test_end,
                    horizon,
                    purge,
                    embargo,
                ),
            )
            validate_fold_isolation(fold)
            folds.append(fold)
            fold_index += 1
            test_start_index += step

    if not folds:
        minimum = initial + 2 * gap + validation + test
        raise TrainingSplitError(
            "no complete walk-forward folds fit; "
            f"need at least {minimum} consecutive daily points for "
            f"horizon={horizon}, purge={purge}, embargo={embargo}"
        )
    fits = sorted(folds, key=lambda value: (value.fold_index, value.generation_id))
    return tuple(fits)


def fold_indices_for_days(
    fold: FoldSpec, days: Iterable[int]
) -> Tuple[List[int], List[int], List[int]]:
    """Return sorted train/validation/test indices for one generation's days."""
    train: List[int] = []
    validation: List[int] = []
    test: List[int] = []
    for index, raw_day in enumerate(days):
        day = int(raw_day)
        if fold.train_start <= day <= fold.train_end:
            train.append(index)
        elif fold.validation_start <= day <= fold.validation_end:
            validation.append(index)
        elif fold.test_start <= day <= fold.test_end:
            test.append(index)
    return train, validation, test
