# Training Data Export

This directory contains offline tooling for `market-dataset-v1`. It does not run
inside Starsector and does not train at runtime.

职责分工：

- Python 只负责导出、标签/历史惯性特征生成、manifest 校验和轻量 walk-forward 诊断；
- MATLAB 负责岭回归、参数校准、档位比较和多公司真实/预测走势叠加抽查；
- Python 白名单特征绝不包含 `future_return_*`、`max_drawdown_*`、`target_day_*` 标签列，
  衍生特征只读取当前日和过去日，防止把已经发生的结果冒充模型预测。

## 一键导出

最省事的入口是 `export_training_data.py`。直接双击或无参数运行会弹出文件夹选择框；选择
`sector_bourse_training`（也可直接选某个 `ds-...` 目录）后，自动导出市场和公司停产两类
数据到输入目录旁的 `training-export`：

```powershell
python tools\training\export_training_data.py
```

也可在命令行直接传目录，适合把脚本和收到的训练文件夹一起使用：

```powershell
python tools\training\export_training_data.py `
  "C:\收到的训练文件夹\sector_bourse_training"
```

输出目录包含：

- `market-labeled.csv` 及其 `.manifest.json`；
- 若归档中存在公司停产数据，则生成 `company-disruption.csv` 及其 manifest；
- `export-summary.json`，记录输入、输出文件、行数和分支策略。

默认 `--branch-policy latest` 只取最近实际保存的市场分支；需要把回档形成的全部末端路径
分别导出时加 `--branch-policy all`。可用 `--output-dir` 改输出位置。此脚本只调用本目录的
导出器，不复制算法，也不依赖游戏安装或额外 Python 包。

## 便携训练归档

训练数据默认按战役作用域写入 `<saves>\sector_bourse_training\<scopeId>\`，而不是跟随某一个
存档槽。每个 `<scopeId>` 是一个独立、可直接转交的文件夹：

```text
sector_bourse_training/
└── ds-.../
    ├── training-archive.json
    ├── market-dataset-v1/
    │   ├── dataset.json
    │   └── observations-<generation>-<day>-<tick>-<fingerprint>.json
    └── company-disruption-observation-v1/
        ├── dataset.json
        └── observations-<generation>-<day>-<tick>-<fingerprint>.json
```

同一战役的自动存档、手动存档、“另存为”和覆盖旧档共享同一个作用域目录；删除任一存档槽
不会删除归档。不同新战役使用不同 `ds-...`，但都可以放在同一个
`sector_bourse_training` 根下，导出器会递归发现并按稳定作用域隔离。对方发来整个根目录或
其中任意一个 `ds-...` 目录后，直接把该目录作为 `--input` 即可，不需要游戏安装目录。

旧版本的数据仍留在各存档槽的 `sector_bourse\datasets\<scopeId>\`。用收集器无损复制到便携
归档，重复执行会按内容去重，不删除源目录：

```powershell
python tools/training/collect_training_archive.py `
  --input <Starsector 目录>\saves `
  --output <Starsector 目录>\saves\sector_bourse_training
```

确认归档可正常导出后，旧存档槽及其训练子目录可以按玩家意愿单独清理；便携归档不依赖它们。

把任意便携归档、作用域目录、旧数据集目录或 saves 根导出为带标签 CSV：

```powershell
python tools/training/export_market_dataset.py `
  --input <收到的训练文件夹> `
  --output build\training\market-labeled.csv
```

同一战役分散在多个旧存档槽或收到多份互补归档时，可以重复传 `--input`。相同稳定作用域会
合并：相同 committed 快照自动去重，跨段连续日期恢复标签；不同作用域才把作用域前缀写入
`generationId`，避免两个独立战役都使用 `0000000001` 时串档。记录中断或关闭采集造成的
真实缺口不会补造行情，也不会计算跨缺口的历史收益与未来标签；walk-forward 按实际观察到的
日序列切折，并用真实 `dayId` 检查 purge/embargo。

### 回档与分支

- 游戏只在保存成功后落盘；同一状态的观察按“去掉 `recordedAt` 后的完整文档内容”寻址，
  所以重复读档、复制同一份归档或覆盖同一个存档不会重复写文件。
- 回档后走出另一条路径时，同一 `generation/day/tick` 的不同内容会得到不同内容指纹并同时
  保留。旧分支不会被覆盖，也不会像旧实现那样因同名冲突停止后续采集。
- 导出器用每条记录的 `previousDaySummaryHash` 连接前日 `snapshotHash`，重建从根到末端
  的完整分支。默认 `--branch-policy latest` 优先取最近实际保存的末端路径；同一快照在
  复制件之间保留最早记录时间，再按记录时间、终点日、tick、路径长度和快照哈希确定性排序。
  旧数据缺少 `recordedAt` 时自然退化为按终点日和 tick 选择。旧分支仍在归档中。
- 显式传 `--branch-policy all` 才会导出所有末端路径。每个末端成为带 `::branch-...` 后缀
  的独立 `generationId`，共享公共前缀会被重复放入各分支，适合专门比较不同回档走向。
- 如果同日存在多个前驱，而 `previousDaySummaryHash` 又无法确定当前节点属于哪条分支，导出
  会失败关闭，不按文件名、修改时间或目录顺序猜测。可重新运行
  `collect_training_archive.py` 补齐旧数据，或保留完整归档后再导出。

多个 100–300 天存档段可以累积短中期训练样本，但 365 天直接收益标签仍要求单段至少
366 个连续日；不能把两个存档的首尾硬接成一条假连续价格序列。

单存档长期运行时推荐保留完整连续序列，导出时用 366 天窗口和较小步长覆盖边界：

```powershell
python tools/training/export_market_dataset.py `
  --input <Starsector 目录>\saves\sector_bourse_training `
  --output build\training\market-labeled.csv `
  --window-days 366 --window-stride-days 180 `
  --require-min-days-per-series 400
```

The exporter:

- recursively accepts portable archives, campaign scope folders, legacy save roots and direct
  dataset directories; accepts both `observations-*.json` and `observations-*.json.data`
  without staging or renaming source files;
- when the same logical observation exists as both raw `.json` and legacy `.json.data`,
  prefers the raw `.json` and ignores its legacy sidecar; standalone `.json.data` remains supported;
- groups by `dataset_scope`, `generationId` and `instrumentId`, then reconstructs branch paths
  from `previousDaySummaryHash -> snapshotHash`;
- exposes at most 366 consecutive daily observations per training window while the source dataset
  can grow without a day limit; 365 forward intervals need the anchor day plus day 365;
- supports overlapping windows with `--window-days` and `--window-stride-days`;
  重叠窗口会合并同一 `generation/instrument/day` 行，并优先保留标签更完整的版本；
- defaults to `--window-days 366` and `--window-stride-days 365`, and rejects `--window-days`
  above 366;
- keeps the highest committed tick for the same parent/day while preserving distinct branch
  states; identical snapshots deduplicate, while the same snapshot hash with different payload
  or an unresolvable branch predecessor fails closed;
- emits `1/2/3/5/10/20/40/60/90/120/180/240/365` day forward returns and maximum drawdown;
- stops labels after a missing day instead of filling the gap;
- writes `*.manifest.json` v2 with input/output SHA-256, manifest payload SHA-256,
  structured feature/label/window schema, horizons, label coverage and branch-selection quality,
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
  --input <收到的训练文件夹> `
  --output build\training\company-disruption.csv
```

The exporter validates `company-disruption-observation-v1` documents, preserves missing
facility evidence as empty CSV cells (never zero), rejects market-only input, and writes a
manifest with source/output SHA-256, required training columns, and complete/incomplete row
counts. It also accepts portable archive roots and multiple `--input` roots. The producer records
this dataset from committed company lifecycle and shutdown baseline state whenever developer mode
market dataset recording runs. 当前公司停产记录尚无 `previousDaySummaryHash` 级别的分支链接，
因此同一身份若出现不同保存批次，导出器保留归档中的全部原始文件，并在 CSV 中确定性采用
`recordedAt` 较新的观察。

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
- permits recording gaps left by the exporter, splits folds on observed daily points, and keeps
  purge/embargo checks against the real `dayId` so missing days are never invented;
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
