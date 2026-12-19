# Sector Bourse Rust Workspace

This workspace is the parity-first Rust foundation for the Sector Bourse domain kernel. It is built
before the production authority switch and must reproduce the frozen Java vectors for values,
checked arithmetic, canonical bytes, state hashes, staged/atomic ledger publication, orders,
order values, execution intents, Stage 3 lot evidence, market impact state, settlement, and replay.

## Gates

```powershell
cargo fmt --all --check
cargo clippy --locked --workspace --all-targets -- -D warnings
cargo test --locked --workspace
cargo build --locked --workspace --release
```

Current market parity foundation:

- `sxb-market` implements the immutable `ImpactState`, `LiquiditySnapshot`, and
  `LiquidityDayState` values with Java-compatible `IMPACT_STATE_V1`,
  `LIQUIDITY_SNAPSHOT_V1`, and `LIQUIDITY_DAY_STATE_V1` canonical hashes.
- `sxb-products` defines source-namespaced commodity identity, listing policy/state,
  exchange venue legality, cash-settled contract metadata, index definitions, and
  strict canonical product catalog snapshots.
- `sxb-corporate` also defines NPC dividend actions and record-date receivable/payable
  claims; ledger posting and player UI remain application/adapter follow-up work.
- `FillStagedCommitMarketStateV1` binds the three values with lifecycle and availability enums.
- `ParticipantOpenInput` covers the open-time signed seed, activity, participation, quality, and
  `PARTICIPANT_OPEN_INPUT_V1` hash.
- `ParticipantLiquidityInput` covers tick-level flows, pressure, participation, quality, and
  `PARTICIPANT_LIQUIDITY_INPUT_V1` hash, including the genesis previous-snapshot sentinel.
- `FillImpactTransitionPolicyV1` covers the policy hash and deterministic BUY/SELL pressure
  transitions; shared `OrderSide` now lives in `sxb-types` and is re-exported by `sxb-orders`.
- `InstrumentSpec` and `MarketBaseSnapshot` cover Stage 2A listing metadata, event tags,
  volatility/availability, and their Java-compatible hashes.
- `FillJournalEntryV1` and `FillParticipantImpactRecordV1` carry the fill idempotency fence and
  before/after market, impact, day-state, and ledger audit references.
- `ExecutionIntentV1` freezes the validated MVP order field combinations for a future execution
  projection; persistence and routing are not wired yet.
- `FillStagedCommitStage3EvidenceV1` binds the committed lot version/hash, complete lot list,
  consumed FIFO lots, carrying amount, and instrument to the Java
  `FILL_STAGE3_LOT_EVIDENCE_V1` hash.
- `FillStagedCommitRecordV1::new_envelope` binds the complete fill record graph and validates
  identity, generation, market-hash, journal/attribution, policy, ledger, and Stage 3 references.
- `validate_closure` adds canonical market-object checks, budget conservation, exact impact
  re-derivation, FIFO carrying proof, and side-specific ledger economics. It is not yet wired into
  record construction, publication, snapshot codecs, or Save authority.
- A Java-issued coordinator fixture pins record, market before/after, child identities, journal key,
  and policy hash for both Java and Rust tests.
- `RuntimeFillSnapshotV1` validates the market parent chain, edge coverage, market-only tick/day
  transitions, record ordering/uniqueness, and the Java-compatible snapshot state hash.
- The snapshot codec encodes and strictly decodes the exact canonical JSON schema, revalidates all
  domain invariants, and rejects non-canonical source text.
- `RuntimeFillPortfolioSnapshotV1` validates primary/lane identity, synchronized generation/day/tick
  baselines, shared policy, lexical instrument order, and the Java-compatible portfolio state hash.
  Its canonical JSON codec embeds the strictly decoded per-instrument fill snapshots.
- The portfolio exposes the canonical `sector_bourse.gen.<generation>.market` part key and decodes
  both current portfolio payloads and legacy singleton fill-snapshot payloads.
- `RuntimeMarketPartV1` fences the portfolio to the expected generation and exposes canonical
  MARKET payload/key/state-hash access for StateStore composition.
- The opening-balance journal slice owns claim/payload/claim/intent/snapshot hashes,
  PREPARED/APPLIED/ABANDONED lifecycle transitions, canonical ordering, and strict canonical JSON.
- The wallet-saga journal slice owns all durable wallet states, frozen transfer boundaries,
  deterministic transaction identities, snapshot hashing, and strict canonical JSON parity.
- The combined generation journal composes opening and wallet evidence with the exact Java field
  order, optional-wallet rule, domain-separated composed hash, and strict nested tamper rejection.
- `sxb-statestore` manifest values cover part descriptors, Java UTF-16 versus UTF-8 measurements,
  required-domain rules, optional HISTORY, lexicographically ordered hashes, and strict canonical
  JSON encode/decode.
- `sxb-statestore` root values cover active/previous manifests, metadata seals, recovery references,
  terminal tombstones, and the canonical root commit identity.
- `GenerationPartSetV1` requires the exact six runtime domains, preserves their payload text,
  derives Java-compatible descriptors, and builds the existing all-six manifest without writing
  physical keys or selecting an active generation.
- `GenerationRootPublicationPlanV1` verifies a canonical root/manifest/PartSet match and emits the
  Java-compatible seven-step write order: six generation domains followed by root last.
- `RootLastPublisherV1` executes that plan over a fault-injectable text-map port, verifies all
  payloads, stable sidecar/recovery reads, and two stable root reads, then restores prior values in
  reverse order on failure.
- `RootLastLoaderV1` stable-reads the active canonical root, verifies the manifest against all six
  descriptors, validates recovery, and returns the exact PartSet plus raw sidecar text; an invalid
  active generation falls back to a complete previous manifest with read-only selection evidence.
  A canonical terminal root returns `Decommissioned` only without legacy/retained generation
  evidence; unknown `sector_bourse.*` keys fail before root selection.
- Missing roots classify as `New`, `OrphanReadOnly`, or `MigrationRequiredReadOnly` using the same
  legacy and sector-evidence precedence as Java StateStore.
- `PublicationRecoveryV1` preserves exact optional recovery text, validates schema one, and binds
  its UTF-8 hash/version to the root reference; recovery is written after parts and before root.
- `PublicationSaveAttemptSidecarV1` accepts only exact sidecar text approved by a caller-supplied
  validator and fixes its key; plans write it before the six generation domains.
- `SaveAttemptRecoveryRecordV1` now has a strict Rust schema-v1 codec with callback/disk evidence,
  all lifecycle enums, identity/coupling checks, and callback/disk/attempt/record hashes. A
  Java-generated canonical fixture pins the exact JSON and hashes.
- `SaveAttemptSettlementCasV1` applies the exact `(record_version, record_hash)` precondition,
  validates the active-root relationship and one allowed transition, writes the canonical sidecar,
  verifies two exact reads, restores prior text on failure, and returns `WRITE_LOCKED` when rollback
  cannot be proven.
- The ABI-2 Java 17 shadow probe loads the single DLL and invokes the CAS through bounded JSON values
  without touching the live persistent-data map or releasing the production write barrier.
- `sxb-settlement` covers committed termination events, event/snapshot hashes, canonical ordering,
  strict JSON parity for the first Stage 3 settlement slice, and the append-only Java-compatible
  `TerminationPriceRecordV1`、`TerminationExecutionPlanV1`、`TerminationExecutionQueueV1`
  `TerminationExecutionBatchV1`, `TerminationSettlementCashflowV1`,
  `TerminationSettlementCommandV1`, `TerminationSettlementResultV1` and the complete
  `TerminationStoreSnapshotV1`
  hashes/codecs, including fee-policy closure, certified-record binding, plan references, and
  queue quantity/sequence conservation, committed batch quote/notional closure, cashflow
  posting/payload hashes, Java-compatible int/long ranges, ledger kind/status settlement gates,
  recomputed termination-batch identity, canonical cross-length ordering, complete result hashing,
  and the full store edge graph.
- `sxb-corporate` also owns exact COMPANIES/CORPORATE generation parts. Settlement child JSON is
  decoded only by `sxb-settlement`; corporate validation binds company, event, quote, command,
  result, queue, batch, and cashflow ownership without duplicating the settlement schema.
- `sxb-application` now assembles all six physical owner payloads by first invoking their existing
  decoders, then producing the exact PartSet, manifest, root-last publication plan, and caller-bound
  root envelope. It supports the frozen legacy HISTORY shape and rejects non-canonical equivalents.
- `SaveReloadServiceV1` executes the complete text-map save chain and immediate reload with
  generation-overwrite protection, pending-sidecar rejection, stable-read enforcement, previous
  read-only fallback, terminal roots, and a single-owner thread fence.
- ABI 3 exposes a bounded generation-assembly shadow through JNI in addition to the save-attempt CAS
  shadow. The Java 17 probe verifies the same manifest/root identities and seven-write root-last
  order, but does not write the production map or switch authority.
- `LiveCashStockRuntimeV1` provides the first deterministic Rust cash-stock runtime: multi-instrument
  quotes, order preview/submit/cancel, reservations, FIFO positions, fees, DAY/GTC, partial fills,
  tick/day progression, idempotent replay, and direct snapshot restore.
- ABI 4 adds a stateful handle shadow with owner-thread and generation/sequence fences, bounded JSON
  requests, closed tombstones, capacity limits, and panic containment. Its current adapter is still
  a value-only shadow and is not yet wired to the live runtime.
- `sxb-corporate` covers stable company IDs, market observations, observation batches, lifecycle
  state/event/batch-record/snapshot hashes, independent-market constraints, and the default NPC
  aggregation gate.
- Java-authored fixtures cover absent and present pressure evidence.
- The root-last executor and save-attempt CAS settlement are in-memory and port-based; the real game
  map adapter, process-level locking, Save barrier, and process-crash recovery are still pending.

StateStore parity also includes the six canonical generation-domain suffixes and the exact
`HISTORY` placeholder codec/hash.

The eventual release packages one Windows x64 `sector_bourse_core.dll`. Until all migration gates
pass, Java remains the only writable production authority.

## Local performance probes

```powershell
cargo run --release --locked -p sxb-application --example live_candidate_fork_benchmark
```

The live-command candidate benchmark compares the former canonical snapshot/restore fork with the
direct in-memory clone used by the ABI handle. It measures candidate creation only, not order
matching, commit hashing, JSON/JNI, or gameplay FPS.
