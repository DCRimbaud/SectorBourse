# Training Data Export

This directory contains offline tooling for `market-dataset-v1`. It does not run
inside Starsector and does not train at runtime.

职责分工：

- Python 只负责导出、标签/历史惯性特征生成、manifest 校验和轻量 walk-forward 诊断；
- MATLAB 负责岭回归、参数校准、档位比较和多公司真实/预测走势叠加抽查；
- Python 白名单特征绝不包含 `future_return_*`、`max_drawdown_*`、`target_day_*` 标签列，
  衍生特征只读取当前日和过去日，防止把已经发生的结果冒充模型预测。

## 一键导出

最省事的入口是 `export_training_data.py`。直接双击或无参数运行会优先发现工作目录/脚本旁
的 `sector_bourse_training` 或名称含训练关键词的 ZIP，否则弹出文件夹选择框；选择后自动
导出市场和公司停产两类数据到第一个输入旁的 `training-export`：

```powershell
python tools\training\export_training_data.py
```

也可在命令行直接传一个或多个文件夹/ZIP，适合把脚本和收到的训练包一起使用：

```powershell
python tools\training\export_training_data.py `
  "C:\收到的训练包A.zip" "C:\收到的训练包B.zip" `
  --branch-policy all
```

输出目录包含：

- `market-labeled.csv` 及其 `.manifest.json`；
- 若归档中存在公司停产数据，则生成 `company-disruption.csv` 及其 manifest；
- `export-summary.json`，记录输入、输出文件、行数和分支策略。

脚本支持旧 `saves` 根、`sector_bourse_training` 根、单个 `ds-...` 目录、具体数据集目录和
ZIP；多个输入会合并并由稳定作用域隔离。ZIP 先校验全部成员再流式解到系统临时目录，拒绝
路径穿越、加密成员和符号链接；结果先写入目标目录内的临时舞台，全部成功后才替换正式
CSV/manifest/summary，失败时保留上一次完整结果。

默认 `--branch-policy latest` 取最近实际保存的末端路径；需要把回档形成的全部末端路径分别
导出时加 `--branch-policy all`。仅存在市场或仅存在公司停产数据时只导出存在的那类，两类
都没有时明确失败。可用 `--output-dir` 改输出位置。此脚本只调用本目录的导出器，不复制
算法，也不依赖游戏安装或额外 Python 包。

发布到 GitHub Releases 时使用同一个打包入口生成源码 ZIP 与单文件 `.pyz`：

```powershell
python tools/training/package_training_exporter.py `
  --version 0.9.55-preview `
  --output-dir build/release/v0.9.55-preview
```

`.zip` 解压后双击 `export_training_data.py`；`.pyz` 可直接用
`python SectorBourse-Training-Export-<version>.pyz` 运行。两者只包含离线导出所需模块、
说明和许可证，不包含测试、真实训练数据、存档或本机路径。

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
- 市场导出器直接用 `previousDaySummaryHash -> snapshotHash` 建图；公司停产记录同时保存
  对应市场的 `marketSnapshotHash` 与 `marketPreviousDaySummaryHash`，复用同一分支图实现。
  默认 `--branch-policy latest` 优先取最近实际保存的末端路径；同一快照在复制件之间保留
  最早记录时间，再按记录时间、终点日、tick、路径长度和快照哈希确定性排序。旧数据缺少
  `recordedAt` 时自然退化为按终点日和 tick 选择。旧分支仍在归档中。
- 显式传 `--branch-policy all` 才会导出所有末端路径。每个末端成为带 `::branch-...` 后缀
  的独立 `generationId`，共享公共前缀会被重复放入各分支，适合专门比较不同回档走向。
- 如果同日存在多个前驱，而 `previousDaySummaryHash` 又无法确定当前节点属于哪条分支，导出
  会失败关闭，不按文件名、修改时间或目录顺序猜测。可重新运行
  `collect_training_archive.py` 补齐旧数据，或保留完整归档后再导出。
- 每个 `market-dataset-v1` 与 `company-disruption-observation-v1` 文档及其 `dataset.json`
  都带有 `marketModelVersion`。当前要求为 `market-wave-v2`；缺失该字段的旧版样本，或版本
  不一致的混合归档会直接导出失败。价格内核改变长期动力学后，旧标签已经不能代表当前市场，
  必须删除旧训练目录并用新内核重新采集，不能与新版样本拼接。

多个 100–300 天存档段可以累积短中期训练样本，但 365 天直接收益标签仍要求单段至少
366 个连续日；不能把两个存档的首尾硬接成一条假连续价格序列。

采集量建议：`366` 天只够形成首批 365 日标签；约 `1900` 天可形成约 3 个年度级折；
`1900–2920` 天（约 5–8 年）更适合判断长期模型是否稳定。8–10 年后继续累积是否还有收益
取决于市场状态覆盖，不能只按天数外推。单折训练窗口限制为最近约 366 天，是控制状态漂移的
滚动窗口，不替代长期总归档。`market-wave-v1` 时代采集的归档，无论天数多少，都只记录了
旧内核“快速拉回基本面”的路径，升级到 `market-wave-v2` 后必须整体重新采集。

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
- requires `marketModelVersion=market-wave-v2` on every source document and writes the same
  version into the manifest, preventing obsolete labels from being mixed into a new training set;
- derives multi-horizon features needed by the new regime model: 60/120/180-day price momentum,
  20/60-day realized volatility, 1-180-day company economic-flow/asset changes, and 60-day
  faction/sector expansion proxies;
- stops labels after a missing day instead of filling the gap;
- writes `*.manifest.json` v3 with input/output SHA-256, manifest payload SHA-256,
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
manifest with source/output SHA-256, required training columns, branch resolution statistics,
and complete/incomplete row counts. It accepts portable archive roots and multiple `--input`
roots. The producer records this dataset from committed company lifecycle and shutdown baseline
state whenever developer mode market dataset recording runs, and attaches each record to its
market snapshot lineage. 新记录可完整重建回档分支；旧记录没有市场摘要时按唯一前日状态兼容
续接，若同日存在多个旧状态且无法用摘要判定后继，则失败关闭，不静默拼成假时间线。

MATLAB 文件按三层命名和存放，打开 `tools/training` 根目录时只需关注 `TOP_*.m`：

- `TOP_*.m`：用户/研究者直接调用的顶层入口，共 8 个；
- `internal/sxb_train_internal_*.m`：共享数值、校验和绘图实现，不直接调用；
- `tests/test_*.m`：离线回归测试。

顶层入口会自动把 `internal/` 加入 MATLAB path，所以普通使用只需
`addpath('tools/training')`。各入口共享一组独立公共模块，而不是各自复制训练循环：

- `sxb_train_internal_require_columns` / `existing_columns` / `feature_matrix`：
  必需列与白名单特征校验、混合列类型数值化、逐行缺失检测；
- `sxb_train_internal_fold_masks` / `walk_forward_ridge`：严格按 `generation + dayId`
  切片、只在训练折标准化/拟合、汇总测试预测与原始单位系数；
- `sxb_train_internal_standardize` / `ridge_fit` / `regression_metrics`：
  有限值校验、增广最小二乘稳定求解和统一回归/方向指标；
- `sxb_train_internal_validate_horizon` / `validate_ridge_lambda` / `write_json`：
  统一参数边界和原子 JSON 发布。

所有入口都拒绝 NaN/Inf、空 generation、类型错误和缺失必需列，不把缺失值补成 0，也不依赖
Statistics and Machine Learning Toolbox。

Run the base-MATLAB offline ridge/event-response analysis:

```matlab
addpath('tools/training');
result = TOP_analyze_long_horizon( ...
    'build/training/market-labeled.csv', 365, ...
    'build/training/analysis-365', 1000, ...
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
event-response buckets, and aggregate metrics. Event-response abnormal returns subtract the
cross-sectional mean inside the same `(generationId, dayId)`; missing pressure is excluded
instead of being mislabeled as zero pressure.

Compare director levels and the model ceiling on the same split:

```matlab
comparison = TOP_compare_director_levels( ...
    'build/training-replay/market-training.csv', ...
    'build/training-replay/director-levels', 1000);
```

The comparison writes `director-level-comparison.csv` with fold count, purge/embargo,
MAE, RMSE, correlation, ordinary/balanced direction accuracy, and RMSE improvement over
the train-mean baseline. Every level and the ceiling use exactly the same fold boundaries
for a given horizon; horizons that cannot fit a complete fold are omitted.

Calibrate the underlying price-response model before training the director:

```matlab
calibration = TOP_calibrate_underlying_model( ...
    'build/training-replay/market-training.csv', ...
    'build/training-replay/underlying-calibration', 100);
```

It estimates per-horizon pressure, retail, institution, liquidity and
pressure-liquidity coefficients, plus an event impulse curve, peak response and
half-life. These are candidate parameters only; production constants are not
changed automatically.

Generate multi-company actual-vs-forecast overlay charts for spot checks:

```matlab
overlays = TOP_plot_prediction_overlays( ...
    'build/training/market-labeled.csv', 5, ...
    'build/training/overlays-5', ...
    'MaxCompanies', 4, 'RidgeLambda', 1000, ...
    'InitialTrainDays', 60, 'ValidationDays', 15, 'TestDays', 15, ...
    'StepDays', 15, 'PurgeDays', 5, 'EmbargoDays', 2, ...
    'MaxTrainDays', 366);
```

`TOP_plot_prediction_overlays` 只使用 walk-forward `testMask` 的样本外预测收益率换算预测价格，
不读取未来真实价作为模型输入；真实目标日价格只用于对照和误差计算。可用
`'InstrumentIds', ["..."]` 指定抽查公司，或由 `MaxCompanies` 按有效样本量稳定抽取。

每次运行会同时生成“全公司总览”和抽查公司四联面板：

- `overlay-cohort-overview.png/pdf`：预测覆盖（每个目标日多少家公司）、全部公司 RMSE
  分布、预测分桶校准、逐折 RMSE/方向稳定性；
- `overlay-<company>-h<H>.png/pdf`：抽查公司的真实价格/预测、残差、校准散点、滚动 RMSE；
- `overlay-cohort-predictions.csv`：全部公司的逐预测点明细；
- `overlay-<company>-h<H>.csv`、`overlay-cohort-company-metrics.csv`、`overlay-fold-summary.csv`；
- `overlay-summary.csv/json` 与 `overlay-cohort-metrics.json`：公司/天数/预测点/折数覆盖与指标。

`overlay-cohort-predictions.csv` 的列可直接按公司或目标日筛选：`instrumentId`、
`anchorDay`、`targetDay`、`anchorCleanMarkRaw`、`actualTargetCleanMarkRaw`、
`predictedTargetCleanMarkRaw`、`predictedReturnPpm`、`actualReturnPpm`、
`forecastErrorPpm`、`foldIndex`。图中看不到精确值时，以这张表为准。

### 四联图怎么看

- **左上：真实价格与目标日样本外预测。** 蓝线是真实收盘标记价，橙色虚线和圆点只来自
  测试折。看橙点是否围绕蓝线、拐点是否跟得上；如果长期只在蓝线一侧，说明系统性偏高/偏低。
- **右上：样本外预测残差。** 纵轴是“预测收益 − 实际收益”（PPM）。零线附近越好；
  大多数点应落在 ±RMSE 两条线内。若误差长期单边、越来越大，或偶发极大尖峰，说明模型不稳定。
- **左下：校准散点。** 横轴是实际收益、纵轴是预测收益，虚线是完美校准 45° 线。
  点云越贴近对角线、相关性越高越好；若点云水平或斜率明显小于 1，说明模型只敢预测小波动，
  对大涨大跌反应不足。
- **右下：滚动 RMSE。** 绿线是最近若干预测点的误差均方根，虚线是全程 RMSE。重点看是否随
  时间持续抬升；持续抬升意味着市场状态变化后模型失效，需要重新训练或缩短训练窗口。
- **汇总指标。** `RMSE/MAE` 越低越好；`correlation` 衡量同方向线性关系；
  `directionalAccuracy` 只按涨跌方向判断；`balancedDirectionalAccuracy` 把上涨和下跌
  两类分别算准确率再平均，能避免单边牛市虚高。它们都不能只看一个数，要结合四联图判断。

运行 MATLAB 定向回归：

```powershell
matlab -batch "addpath('tools/training'); addpath('tools/training/internal'); addpath('tools/training/tests'); test_training_core_helpers; test_analyze_long_horizon; test_calibrate_underlying_model; test_compare_director_levels; test_plot_prediction_overlays; test_plot_participant_behavior; test_simulate_director_profit;"
```

### 滚动窗口实测结论

在真实 594 天、40 家公司归档上，固定 `InitialTrainDays=60`、验证/测试各 15 天、
步长 30 天和相同 purge/embargo 后，对比扩张窗口与不同 `MaxTrainDays`：

| 预测周期 | 最优窗口 | 测试 RMSE（PPM） | 60 天窗口 RMSE | 结论 |
|---|---|---|---|---|
| 5 日 | 366 天 | 44010.7 | 45617.4 | 60 天明显变差；120–366 天差异较小，长窗口略稳 |
| 20 日 | 366 天 | 57252.0 | 69772.2 | 60/90 天显著恶化；至少保留 120 天，366 天最好 |

扩张窗口与 366 天结果只差约 0.05%–0.07%，说明当前数据下不必无限累积远古历史，也不应把窗口
缩到几十天。建议默认上限 366 天，并按周期参与未来折比较；样本继续增长后再复测 180/366/720
天及时间衰减权重，不能只凭一次回测永久定死窗口。

同一归档上的正则对照还把 `RidgeLambda` 从 10 提到 1000 后，5 日 RMSE 从 44010.7 降到
43531.9、相关从 0.538 升到 0.554；20 日 RMSE 从 57252.0 降到 56238.7、相关从 0.445
升到 0.462。说明 75 个相关特征下轻正则容易过拟合，MATLAB `TOP_*` 与 Python evaluator
因此把 director forecast 默认正则调整为 1000；这仍须用未来新数据复验，不是冻结生产参数。

同一真实归档还比较了稳健 Huber、训练目标 1%/99% 截尾、特征截尾、120/240 天时间衰减、
PCR、 Logistic 方向分类、方向分类×幅度回归、波动率归一化和多模型平均。除时间衰减/逻辑
融合带来不足 0.1 个百分点的方向波动外，没有任何方法改善 RMSE；PCR 与 Logistic 明显
退化。因此当前保留简单、可复现的强正则岭回归，不把这些试验性复杂度塞进生产路径；下一步
需要更多独立岁月/市场状态或真正新的外部特征，而不是继续在同一批数据上堆算法。

### 参与者行为模型 v3 与数据采集

市场内核的参与者日初状态已升级为 `participant-flow-v3`。它不新增存档结构字段，所以旧存档仍可
直接读取；旧日已经提交的快照哈希与 v2 策略保持原值，下一次市场日才按新递推生成 v3 状态。
当前递推遵循以下现实行为约束：

- 散户关注度每个缺失日保留 `3/4`，强情绪额外增加关注度；情绪至少保留数日而不是一天清零。
- 散户情绪在注意力高时获得非线性羊群反馈，压力消息改变情绪；无新消息时逐步衰减并被边界夹紧。
- 机构估值缺口按 `7/8` 慢衰减，目标敞口由持续估值缺口派生，形成多日分批再平衡而不是一天到位。
- 势力战略压力按 `7/8` 保留，资金流仍受策略权重和 `50 bps` 单日压力上限约束，最终日开价格
  仍经过生产 `5%` 总护栏。
- 所有字段为有界定点整数；旧状态 v2 与旧策略哈希继续可读，不能在未说明的情况下混算哈希。

`market-dataset-v1` 的参与者观察现在额外导出可验证的日初资金流观测：
`retailFlowPpm`、`institutionFlowPpm`、`factionFlowPpm`、`flowPressureBps`。这些字段只在
新采集记录中出现；旧记录缺失保持空值，不伪造为 0。散户流与机构流直接由提交后的状态、
策略和噪声身份重建，始终可精确复现；势力流还要除以流动性缩放前的原始活动量，而开盘快照
只保存缩放后的日预算，取整后无法无损反推。因此当 `factionActivityDeltaPpm != 0` 时，
`factionFlowPpm` 与依赖它的 `flowPressureBps` 写为 `null`，导出器保留为空字段，不把重建值
冒充当日真实开盘冲击。它们已加入 `TOP_training_feature_columns().participant`，用于让预测
模型观察可验证的公开情绪反馈和资金足迹，而不会读取任何隐藏内部状态。导出器按整个数据集
检查这四列：只有全部有效参与者行都具备该字段时才写入 CSV；旧档或存在显式空值时整列从
CSV 省略，源 JSON 仍保留，避免 MATLAB 的“任一特征缺失即整行无效”规则把旧样本丢掉。

生成确定性 Rust 行为轨迹并画中文叠线图：

```powershell
cd rust
cargo run --locked -p sxb-sim --example participant_behavior -- ..\build\training\participant-behavior.csv
cd ..
matlab -batch "addpath('tools/training'); TOP_plot_participant_behavior('build/training/participant-behavior.csv','build/training/participant-behavior-plot');"
```

`participant-behavior-v3.png` 用收盘价收益、相对无消息基线的价格偏离、资金压力、散户情绪/
关注度和机构目标敞口叠线比较无消息、单日利好、连续亢奋、连续恐慌与正负交替五种情景。
价格映射调用生产 `apply_market_reference_move` 和 `apply_participant_flow_pressure`；
MATLAB 仅做格式化与绘图。

### 交易总监策略、容量与杠杆模拟

`TOP_simulate_director_profit` 把同一批 walk-forward 样本外预测映射为可执行成交，比较策略、
资金规模和杠杆，而不是用方向准确率代替盈利。它先为每个不重叠 cohort 选择预测为正的前
`TopFraction` 公司，再统一应用生产 `liquidity-impact-v2`、真实 bid/ask 价差、单日活动量比例、
tick/日预算、整手约束和 1 bp/日融资费。当前普通订单费用率为 0，因此不另收手续费。

```matlab
addpath('tools/training');
profit = TOP_simulate_director_profit( ...
    'build/training/market-labeled.csv', 5, ...
    'build/training/director-profit-h5', ...
    'CapitalScales', [1e6, 1e7, 1e8, 1e9, 1e10], ...
    'Leverages', [1, 2, 5], ...
    'PolicyNames', ["twap_equal", "signal_weighted", "risk_parity", ...
        "liquidity_aware", "scout_ladder"], ...
    'RidgeLambda', 1000);
```

五种策略回答的是不同问题，不应只按最高收益挑一个：

| 策略标识 | 含义 | 主要对照点 |
|---|---|---|
| `twap_equal` | 前档公司等权，建仓和退出窗口均匀切片 | 最中性的执行基准 |
| `signal_weighted` | 仍取前档公司，按正预测收益强度分配并限制单公司权重 | 预测强弱是否值得集中 |
| `risk_parity` | 按过去20日实现波动率倒数分配，并限制单公司权重 | 降低高波动公司对组合的主导 |
| `liquidity_aware` | 综合信号与低波动先验，再按实际可成交容量水填 | 容量不足时能否少留闲置资金 |
| `scout_ladder` | 先投入小仓，价格相对锚点走强且未超预测目标时逐步加仓；到达预测收益阶梯后每日限速减仓，最后按退出窗口清仓 | 分批埋伏、确认加仓和慢速止盈是否更稳 |

`scout_ladder` 的默认节奏为：首笔少仓占计划仓位的 25%，趋势确认只允许在
`cleanMarkRaw >= anchorCleanMark` 且未超过预测目标价时继续加仓；预测收益的
50%/75%/100%/125% 分别授权释放原持仓的 15%/15%/20%/20%，但每日最多释放 20%，
余仓在最后退出窗口均匀完成。它不以下跌摊平代替趋势确认。所有策略都按实际成交现金限制
在分配预算内，因此建仓窗口内价格上涨不会把部署率推过 100%。

输出包括：

- `director-profit-scenarios.csv`：资金 × 杠杆 × 策略的累计收益、最大回撤、部署率、
  容量利用率、冲击、融资费和逐 cohort 净值；
- `director-profit-overview.png/pdf`：上排为最低/最高杠杆下各策略收益随资金变化，左下为
  最高杠杆部署率，右下为最接近 1 亿资金的回撤；
- `director-profit-summary.json`：样本外折数、执行窗口和全部模拟假设。

图中的读法：上排曲线随资金规模下降，说明容量或自身冲击开始成为约束；同一资金下曲线
越低越容易被自身交易成本吃掉。左下越接近 100%，说明目标仓位越能实际部署；低于 100%
可能是容量上限，也可能是 `scout_ladder` 的趋势确认没有满足。右下回撤越低越稳，但低回撤
很可能同时意味着低投入，必须和上排收益、左下部署率一起看；只看单一策略的最高收益会误判。

在真实 594 天、40 家公司归档上的样本外结果（费用率为 0，未模拟完整保证金强平）：

| 周期 / 场景 | `twap_equal` | `signal_weighted` | `risk_parity` | `liquidity_aware` | `scout_ladder` |
|---|---:|---:|---:|---:|---:|
| 5日，1M，1x | 498.01% | 618.17% | 385.21% | 488.45% | 110.94% |
| 5日，100M，1x | 69.48% | 69.50% | 69.43% | 69.19% | 46.45% |
| 20日，1M，1x | 10.86% | 12.29% | 11.25% | 11.58% | 18.47% |
| 20日，100M，1x | -1.93% | -2.23% | -2.17% | -2.02% | 2.06% |
| 60日，1M，1x | 15.77% | 20.93% | 13.28% | 18.63% | 19.65% |
| 60日，100M，1x | 4.14% | 5.66% | 2.27% | 3.89% | 10.31% |

5 日短周期的小资金结果极高，是因为它是 48 个不重叠 cohort 的连续复利代理收益，且只来自
一份历史归档；不能外推成稳定年化收益。20/60 日买入并持有基准在 100M 以上会出现负收益，
说明预测弱、价差和容量会一起吞掉账面方向优势。`scout_ladder` 在这些长周期场景中收益更
稳、回撤更低，部分原因是它经常只完成计划仓位的一部分，并非预测突然变准。当前没有足够
独立存档支持把任何策略冻结为生产默认。

成本口径要求逐场景严格闭合：

`净值盈亏 = 干净价毛利 - 价差成本 - 冲击成本 - 融资费`。

融资费按 cohort 每日负现金余额收取 1 bp 单利，实际未借入时不会收费。风险审计另外按真实
日线成交路径逐日盯市重建现金、持仓市值、总敞口与生产强平阈值，输出
`intraperiodMaxDrawdownPpm`、`marginBreachCount` 和 `minMarginRatioPpm`；当前仍是**只多做多
加杠杆**模拟，未把做空借券费、空头分红、逐日强平实际成交与订单簿排队接入，不能把
`marginBreachCount=0` 当成完整风控证明。模拟器不把自身冲击推高的账面价格重复算成利润；
上述结果属于离线容量与风险观察，不能替代实机影子运行。

`Leverages` 只接受生产支持的 `1.0–5.0` 倍半档（`1.0、1.5、…、5.0`）。生产强平线以
**初始保证金**为基数直接取 `46%`，维持线取 `60%`；例如 5 倍杠杆为初始 `20%`、维持
`12%`、硬强平 `9.2%`，不是 `20% × 60% × 46%`。

运行交易总监模拟回归：

```powershell
matlab -batch "addpath('tools/training'); addpath('tools/training/internal'); addpath('tools/training/tests'); test_plot_participant_behavior; test_simulate_director_profit;"
```

### 模型升级边界

离线训练结果不会自动写回 Rust 交易内核。模型候选先留在 MATLAB/Python 层，只有在多个
未来折、多个周期和不同公司子集上同时改善 RMSE、方向、校准与成本后表现，且没有明显恶化
最差公司/回撤后，才冻结为带版本和 SHA-256 的参数包；若公式结构本身没有可复现缺陷，优先
只更新参数包而不改 Rust 内核，避免用一次样本内拟合推动高成本结构改造。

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
