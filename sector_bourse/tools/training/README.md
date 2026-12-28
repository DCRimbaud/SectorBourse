# Training Data Export

This directory contains offline tooling for `market-dataset-v1`. It does not run
inside Starsector and does not train at runtime.

职责分工：

- Python 只负责导出、标签/历史惯性特征生成、manifest 校验和轻量 walk-forward 诊断；
- MATLAB 负责岭回归、参数校准、档位比较和多公司真实/预测走势叠加抽查；
- Python 白名单特征绝不包含 `future_return_*`、`max_drawdown_*`、`target_day_*` 标签列，
  衍生特征只读取当前日和过去日，防止把已经发生的结果冒充模型预测。

Export all committed observation files into a deterministic labeled CSV:

```powershell
python tools/training/export_market_dataset.py `
  --input <Starsector 目录>\saves\<存档目录>\sector_bourse\datasets\<作用域目录>\market-dataset-v1 `
  --output build\training\market-labeled.csv
```

The dataset is bound to the save slot. `<存档目录>` is the actual folder such
as `save_Rimbaud_3447299282657493031`; `<作用域目录>` is the persisted
`ds-...` scope stored in that save. Current saves keep the scope in
persistent-data key `sector_bourse.dataset_scope.v1`. Old datasets under
`saves/common/sector_bourse/datasets` are not migrated or read.

单存档长期运行时推荐保留完整连续序列，导出时用 366 天窗口和较小步长覆盖边界：

```powershell
python tools/training/export_market_dataset.py `
  --input <Starsector 目录>\saves\<存档目录>\sector_bourse\datasets\<作用域目录>\market-dataset-v1 `
  --output build\training\market-labeled.csv `
  --window-days 366 --window-stride-days 180 `
  --require-min-days-per-series 400
```

The exporter:

- accepts both `observations-*.json` and Starsector's live `observations-*.json.data`
  files, without staging or renaming the source dataset;
- when the same logical observation exists as both raw `.json` and legacy `.json.data`,
  prefers the raw `.json` and ignores its legacy sidecar; standalone `.json.data` remains supported;
- groups rows by `generationId` and `instrumentId`;
- exposes at most 366 consecutive daily observations per training window while the source dataset
  can grow without a day limit; 365 forward intervals need the anchor day plus day 365;
- supports overlapping windows with `--window-days` and `--window-stride-days`;
  重叠窗口会合并同一 `generation/instrument/day` 行，并优先保留标签更完整的版本；
- defaults to `--window-days 366` and `--window-stride-days 365`, and rejects `--window-days`
  above 366;
- keeps the highest committed tick for each generation/instrument/day;
- rejects conflicting records with the same tick and different snapshot hash;
- emits `1/2/3/5/10/20/40/60/90/120/180/240/365` day forward returns and maximum drawdown;
- stops labels after a missing day instead of filling the gap;
- writes `*.manifest.json` v2 with input/output SHA-256, manifest payload SHA-256,
  structured feature/label/window schema, horizons, label coverage quality summary,
  and the independent parameter-domain contracts;
- can fail early with `--require-min-days-per-series N` before writing an unusable CSV.

`--purge-days` is not an exporter option: labels are only materialized inside each window and
stop at a missing day. Split isolation is enforced later by the walk-forward evaluator below.

Run the exporter tests:

```powershell
python -m unittest discover -s tools/training -p "test_*.py"
```

Export the developer-mode company disruption observations:

```powershell
python tools/training/export_company_disruption_dataset.py `
  --input <Starsector 目录>\saves\<存档目录>\sector_bourse\datasets\<作用域目录>\company-disruption-observation-v1 `
  --output build\training\company-disruption.csv
```

The exporter validates `company-disruption-observation-v1` documents, preserves missing
facility evidence as empty CSV cells (never zero), rejects market-only input, and writes a
manifest with source/output SHA-256, required training columns, and complete/incomplete row
counts. The producer records this dataset from committed company lifecycle and shutdown
baseline state whenever developer mode market dataset recording runs.

Run the base-MATLAB offline ridge/event-response analysis:

```matlab
addpath('tools/training');
result = analyze_long_horizon( ...
    'build/training/market-labeled.csv', 365, ...
    'build/training/analysis-365', 10, ...
    'InitialTrainDays', 180, 'ValidationDays', 30, 'TestDays', 30, ...
    'StepDays', 30, 'PurgeDays', 365, 'EmbargoDays', 2, ...
    'MaxTrainDays', 366);
```

The MATLAB analysis uses only base matrix algebra. It creates expanding-window
walk-forward folds per generation with a rolling validation block and rolling test block;
passing `MaxTrainDays` caps each fold to its most recent N training days.
Both train-to-validation and validation-to-test boundaries reserve
`max(PurgeDays, horizonDays) + EmbargoDays` days. Standardization and ridge fitting use only
the current training mask. It writes fold coefficients, fold boundaries, fold metrics,
event-response buckets, and aggregate metrics. It does not require the Statistics and
Machine Learning Toolbox.

Compare director levels and the model ceiling on the same split:

```matlab
comparison = compare_director_levels( ...
    'build/training-replay/market-training.csv', ...
    'build/training-replay/director-levels', 100);
```

The comparison writes `director-level-comparison.csv` with fold count, purge/embargo,
MAE, RMSE, correlation, ordinary/balanced direction accuracy, and RMSE improvement over
the train-mean baseline. Every level and the ceiling use exactly the same fold boundaries
for a given horizon; horizons that cannot fit a complete fold are omitted.

Calibrate the underlying price-response model before training the director:

```matlab
calibration = calibrate_underlying_model( ...
    'build/training-replay/market-training.csv', ...
    'build/training-replay/underlying-calibration', 100);
```

It estimates per-horizon pressure, retail, institution, liquidity and
pressure-liquidity coefficients, plus an event impulse curve, peak response and
half-life. These are candidate parameters only; production constants are not
changed automatically.

Generate multi-company actual-vs-forecast overlay charts for spot checks:

```matlab
overlays = plot_prediction_overlays( ...
    'build/training/market-labeled.csv', 5, ...
    'build/training/overlays-5', ...
    'MaxCompanies', 4, 'RidgeLambda', 10, ...
    'InitialTrainDays', 60, 'ValidationDays', 15, 'TestDays', 15, ...
    'StepDays', 15, 'PurgeDays', 5, 'EmbargoDays', 2, ...
    'MaxTrainDays', 366);
```

`plot_prediction_overlays` 只绘制 walk-forward `testMask` 的样本外预测收益率换算出的
预测价格，不读取未来真实价作为模型输入；真实价格只用于对照曲线。可用
`'InstrumentIds', ["..."]` 指定抽查公司，或由 `MaxCompanies` 按有效样本量稳定抽取。

Run the deterministic Python walk-forward diagnostic and cross-check exporter manifests:

```powershell
python tools/training/evaluate_walk_forward.py `
  --csv build\training\market-labeled.csv `
  --output-dir build\training\walk-forward-5 `
  --horizon-days 5 `
  --domain signal_weights `
  --initial-train-days 60 --validation-days 15 --test-days 15 `
  --step-days 15 --purge-days 5 --embargo-days 2 `
  --require-manifest
```

The evaluator:

- validates the sidecar manifest SHA-256 and payload digest before reading labels;
- requires `purgeDays >= horizonDays` and checks that both train/validation and
  validation/test leave the horizon plus embargo gap;
- collapses identical overlapping-window duplicates by
  `(generationId, instrumentId, dayId)` and rejects conflicting features or labels;
- fits feature means/scales and ridge coefficients on the training mask only;
- writes `evaluation.json` and `fold-summary.csv` with fold boundaries, row counts,
  boundary/fit/fold SHA-256s, raw baselines, and a diagnostic spread-cost view;
- marks every result `OFFLINE_DIAGNOSTIC_ONLY` and `productionEligible=false` until the
  underlying parameter domains are frozen and a complete fee/impact cost model exists.

The independent parameter domains are `signal_weights`, `price_response_decay`,
`liquidity_execution`, `company_disruption_valuation`, and `director_forecast`;
`director_policy` is a non-trainable policy contract. `market-dataset-v1` does not contain
company disruption cash-flow columns, so that domain fails closed instead of inventing data.

The CSV is intended for offline MATLAB/Python experiments. No MATLAB or Python
runtime is packaged with the Mod.

Generate a multi-seed dataset from the deterministic no-player replay model:

```powershell
.\tools\generate-training-replay.ps1 `
  -Output build\training-replay\market-training.csv `
  -Stocks 20 -Days 366 -Seeds 1,2,3 -Scenario mixed
```

`Scenario` is `mixed`, `bull`, `bear`, `sideways`, or `pulse`. These are controlled
stress experiments over the same deterministic model, not synthetic random
prices. The CSV includes a `scenario` column so training and evaluation can
stratify by regime. `pulse` emits one event per instrument and is intended for
impulse-response and half-life calibration, not repeated-event regime training.

`-Days` counts observation rows starting at day 0. Use 366 observations to
materialize the complete 1-365 day forward label range (`day 0 -> day 365`);
the 365-day production replay benchmark remains 365 observations. `mixed`
requires bull, bear, and sideways rows and both positive and negative returns
for every horizon that has labels, otherwise no manifest is published.
The offline stress schedules apply bull events every 15 days, bear events
every 5 days, and alternating sideways events every 10 days; `pulse` remains
one event per instrument. These schedules change synthetic data only.

This probe runs only the offline market model. It does not start Starsector and
does not read a save. It writes the feature CSV plus a `.manifest.txt` containing
the output SHA-256, seed/run hashes, regime row counts, and per-horizon
positive/negative/zero/missing label counts.
