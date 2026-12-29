"""训练观察的共享分支图重建工具。

职责：把带有 `snapshotHash` 与 `previousDaySummaryHash` 的日级观察节点重建为从根到末端的
完整路径，并为市场与公司停产数据集提供一致的分支选择顺序。
边界：只处理离线内存节点，不读取文件、不选择数据源，也不修改输入记录。
失败语义：多个开放分支尾无法用前日摘要确定后继时立即失败，禁止按文件名或修改时间猜测。
"""

from __future__ import annotations

from collections import defaultdict
from dataclasses import dataclass, field
from typing import Any, Dict, Generic, List, Sequence, Tuple, TypeVar

PayloadT = TypeVar("PayloadT")
NodeKey = Tuple[int, int, str]


@dataclass(frozen=True)
class BranchNode(Generic[PayloadT]):
    """分支图中的一个不可变日级观察节点。"""

    day: int
    tick: int
    snapshot_hash: str
    previous_hash: str
    recorded_at: str
    payload: PayloadT = field(compare=False, hash=False)

    @property
    def key(self) -> NodeKey:
        return (self.day, self.tick, self.snapshot_hash)


def paths_to_leaves(
    nodes: Sequence[BranchNode[PayloadT]],
    label: str,
) -> List[List[BranchNode[PayloadT]]]:
    """重建连续分支并返回从根到每个末端的完整路径。"""
    ordered_nodes = sorted(
        nodes,
        key=lambda item: (item.day, item.tick, item.snapshot_hash),
    )
    by_hash: Dict[str, List[BranchNode[PayloadT]]] = defaultdict(list)
    by_day: Dict[int, List[BranchNode[PayloadT]]] = defaultdict(list)
    by_key = {node.key: node for node in ordered_nodes}
    for node in ordered_nodes:
        by_hash[node.snapshot_hash].append(node)
        by_day[node.day].append(node)

    parents: Dict[NodeKey, NodeKey | None] = {}
    child_count: Dict[NodeKey, int] = defaultdict(int)
    processed: List[BranchNode[PayloadT]] = []
    for node in ordered_nodes:
        parent: BranchNode[PayloadT] | None = None
        if node.previous_hash:
            linked = [
                candidate
                for candidate in by_hash.get(node.previous_hash, [])
                if candidate.day < node.day
            ]
            if linked:
                parent = max(linked, key=lambda item: (item.day, item.tick))
        if parent is None:
            previous_day = by_day.get(node.day - 1, [])
            distinct_hashes = {candidate.snapshot_hash for candidate in previous_day}
            if len(distinct_hashes) == 1:
                # 兼容缺少前日摘要的旧记录：唯一前日状态可无歧义续接。
                parent = max(previous_day, key=lambda item: item.tick)
            else:
                open_tails = [
                    candidate
                    for candidate in processed
                    if child_count[candidate.key] == 0
                    and candidate.day < node.day
                ]
                if len(open_tails) == 1:
                    # 停止采集或漏记若干天后只有一个未分叉尾时继续该序列；标签层会按真实
                    # dayId 不连续而停止，不会伪造跨缺口收益。
                    parent = open_tails[0]
                elif len(open_tails) > 1:
                    raise ValueError(
                        "cannot disambiguate branch predecessor for "
                        f"{label} day={node.day} snapshot={node.snapshot_hash}: "
                        "multiple open branch tails exist and previousDaySummaryHash did not match"
                    )
            if len(distinct_hashes) > 1 and parent is None:
                raise ValueError(
                    "cannot disambiguate branch predecessor for "
                    f"{label} day={node.day} snapshot={node.snapshot_hash}: previous day has "
                    f"{len(distinct_hashes)} states and previousDaySummaryHash did not match"
                )
        parents[node.key] = None if parent is None else parent.key
        if parent is not None:
            child_count[parent.key] += 1
        processed.append(node)

    # 同一父节点和同日出现多个 tick 时，只保留最高 tick 的最终状态；若低 tick 节点仍有后继
    # 则保留它，避免破坏已记录成链的旧数据。
    parent_keys = {parent for parent in parents.values() if parent is not None}
    groups_by_parent_day: Dict[Tuple[NodeKey | None, int], List[BranchNode[PayloadT]]] = (
        defaultdict(list)
    )
    for node in ordered_nodes:
        groups_by_parent_day[(parents[node.key], node.day)].append(node)
    kept_keys = set(parent_keys)
    for same_parent_nodes in groups_by_parent_day.values():
        highest_tick = max(node.tick for node in same_parent_nodes)
        for node in same_parent_nodes:
            if node.tick == highest_tick:
                kept_keys.add(node.key)

    kept_nodes = [node for node in ordered_nodes if node.key in kept_keys]
    kept_parents = {node.key: parents[node.key] for node in kept_nodes}
    kept_child_count: Dict[NodeKey, int] = defaultdict(int)
    for parent_key in kept_parents.values():
        if parent_key is not None:
            kept_child_count[parent_key] += 1
    leaves = [node for node in kept_nodes if kept_child_count[node.key] == 0]

    paths: List[List[BranchNode[PayloadT]]] = []
    for leaf in leaves:
        reversed_path: List[BranchNode[PayloadT]] = []
        current_key = leaf.key
        while True:
            current = by_key[current_key]
            reversed_path.append(current)
            parent_key = kept_parents[current_key]
            if parent_key is None:
                break
            current_key = parent_key
        paths.append(list(reversed(reversed_path)))
    return paths


def branch_rank(path: Sequence[BranchNode[Any]]) -> Tuple[str, int, int, int, str]:
    """确定性排序分支末端：优先最近实际保存，再按终点日、tick、长度和摘要。"""
    leaf = path[-1]
    return (
        leaf.recorded_at,
        leaf.day,
        leaf.tick,
        len(path),
        leaf.snapshot_hash,
    )
