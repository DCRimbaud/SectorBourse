function resultTable = TOP_compare_director_levels( ...
        csvPath, outputDir, ridgeLambda, varargin)
%TOP_COMPARE_DIRECTOR_LEVELS 比较信息档位与模型上限的样本外预测能力。
%
% 信息档位（逐级加入白名单信息，不按 Mod/公司名 one-hot）：
%   LEVEL_1        资金流压力 + 散户/机构流
%   LEVEL_2        增加关注度、流动性压力与事件
%   LEVEL_3        增加阵营流与成交/剩余合成流动性
%   LEVEL_4        增加开盘/收盘标记价与最终买卖报价
%   LEVEL_5        当前 CSV 中全部通用白名单特征
%   MODEL_CEILING  LEVEL_5 + 少量金融语义交互项
%
% 设计目标：
%   - 所有档位共享同一 CSV、相同 generation/dayId 与相同 walk-forward 折，差异只来自特征集；
%   - 所有档位都调用 sxb_train_internal_walk_forward_ridge，杜绝不同脚本各写一套标准化/拟合顺序；
%   - 每档写出测试集 RMSE、MAE、方向、相关性和训练均值基线，便于判断增加信息的真实边际收益；
%   - 某档位在当前数据缺少足够折时跳过该组合，不拼凑半折；全部组合都失败才整体报错。
%
% 边界：仅离线比较，不修改游戏、存档、Rust 参数或 Mod 配置。

add_internal_path();
if nargin < 1
    error('SectorBourse:Training:InvalidInput', 'csvPath 为必填参数');
end
if nargin < 2 || isempty(outputDir) || strlength(string(outputDir)) == 0
    outputDir = fullfile(fileparts(csvPath), 'director-levels');
end
if nargin < 3
    ridgeLambda = 1000;
end
ridgeLambda = sxb_train_internal_validate_ridge_lambda(ridgeLambda);
if ridgeLambda == 0
    % 该比较用于判断信息量边界，允许 0 会退化成无正则高方差拟合，失去档位比较意义。
    error('SectorBourse:Training:InvalidLambda', ...
        'TOP_compare_director_levels 的 ridgeLambda 必须为正数');
end
outputDir = char(string(outputDir));

tableData = readtable(csvPath, 'VariableNamingRule', 'preserve');
horizons = [1, 2, 3, 5, 10, 20, 40, 60, 90, 120, 180, 240, 365];
levelFeatures = director_level_features(TOP_training_feature_columns());
maxHorizonByLevel = [60; 120; 180; 240; 365];
rows = cell(0, numel(comparison_columns()));

for level = 1:5
    requested = levelFeatures{level};
    try
        features = sxb_train_internal_existing_columns(tableData, requested);
    catch failure
        if strcmp(failure.identifier, ...
                'SectorBourse:Training:NoSupportedFeatureColumns')
            % 旧回放档位字段在真实 Campaign 导出中可能不存在；跳过该档，不阻断
            % LEVEL_5 和 MODEL_CEILING 对真实数据的比较。
            continue;
        end
        rethrow(failure);
    end
    for horizon = horizons
        if horizon > maxHorizonByLevel(level)
            continue;
        end
        row = fit_one_level( ...
            tableData, sprintf('LEVEL_%d', level), level, ...
            horizon, features, ridgeLambda, false, varargin);
        if ~isempty(row)
            rows(end + 1, :) = row; %#ok<AGROW>
        end
    end
end

ceilingFeatures = sxb_train_internal_existing_columns( ...
    tableData, TOP_training_feature_columns().all);
for horizon = horizons
    row = fit_one_level( ...
        tableData, 'MODEL_CEILING', 0, horizon, ...
        ceilingFeatures, ridgeLambda, true, varargin);
    if ~isempty(row)
        rows(end + 1, :) = row; %#ok<AGROW>
    end
end
if isempty(rows)
    error('SectorBourse:Training:NoDirectorLevelResults', ...
        '没有任何档位形成可用比较结果');
end

resultTable = cell2table(rows, 'VariableNames', comparison_columns());
if ~exist(outputDir, 'dir')
    mkdir(outputDir);
end
outputFile = fullfile(outputDir, 'director-level-comparison.csv');
writetable(resultTable, outputFile);
fprintf('DIRECTOR_LEVEL_COMPARISON=PASS rows=%d output=%s\n', ...
    height(resultTable), outputFile);
end

function featureSets = director_level_features(columns)
%DIRECTOR_LEVEL_FEATURES 构造逐级增加信息的特征集合。
flow = ["flowPressureBps", "retailFlowPpm", "institutionFlowPpm"];
attention = ["attentionPpm", "liquidityStressPpm", ...
    "eventCount", "eventPressureBps"];
factionLiquidity = ["factionFlowPpm", ...
    "dailyActivityVolumeUnits", "remainingSyntheticLiquidityUnits"];
prices = ["openingCleanMarkRaw", "closingCleanMarkRaw", ...
    "finalBidRaw", "finalAskRaw"];
featureSets = { ...
    flow, ...
    [flow, attention], ...
    [flow, attention, factionLiquidity], ...
    [flow, attention, factionLiquidity, prices], ...
    columns.all};
end

function row = fit_one_level(tableData, modelName, level, horizon, ...
        requestedFeatures, ridgeLambda, includeNonlinear, splitOptions)
%FIT_ONE_LEVEL 对一个“档位 × 周期”执行共享 walk-forward 岭回归。
targetColumn = sprintf('future_return_ppm_%d', horizon);
available = string(tableData.Properties.VariableNames);
if ~ismember(targetColumn, available)
    row = {};
    return;
end
sxb_train_internal_require_columns(tableData, ...
    {'generationId', 'dayId', targetColumn});
featureNames = sxb_train_internal_existing_columns(tableData, requestedFeatures);

generation = string(tableData.generationId);
generation = generation(:);
dayId = sxb_train_internal_numeric_column(tableData, 'dayId');
target = sxb_train_internal_numeric_column(tableData, targetColumn);
[features, finiteFeatures] = ...
    sxb_train_internal_feature_matrix(tableData, featureNames);
valid = isfinite(target) & isfinite(dayId) & finiteFeatures ...
    & ~ismissing(generation) & strlength(generation) > 0;
if nnz(valid) < 20
    row = {};
    return;
end
target = target(valid);
generation = generation(valid);
dayId = dayId(valid);
features = features(valid, :);
if includeNonlinear
    interactions = feature_interactions(features, featureNames);
    features = [features, interactions]; %#ok<AGROW>
end

fitOptions = struct( ...
    'allowNoFolds', true, ...
    'includeRawCoefficients', false);
try
    fit = sxb_train_internal_walk_forward_ridge( ...
        features, target, generation, dayId, horizon, ...
        ridgeLambda, splitOptions, fitOptions);
catch failure
    if strcmp(failure.identifier, ...
            'SectorBourse:Training:InsufficientFold')
        row = {};
        return;
    end
    rethrow(failure);
end
if fit.foldCount == 0
    row = {};
    return;
end

metrics = sxb_train_internal_regression_metrics( ...
    fit.testActual, fit.testPrediction);
meanBaseline = sxb_train_internal_regression_metrics( ...
    fit.testActual, fit.testMeanPrediction);
firstFold = fit.folds(1);
row = { ...
    modelName, level, horizon, size(features, 2), fit.foldCount, ...
    firstFold.purgeDays, firstFold.embargoDays, ...
    fit.trainRows, fit.validationRows, fit.testRows, ...
    metrics.maePpm, metrics.rmsePpm, metrics.correlation, ...
    metrics.directionalAccuracy, metrics.balancedDirectionalAccuracy, ...
    meanBaseline.rmsePpm, meanBaseline.rmsePpm - metrics.rmsePpm};
end

function nonlinear = feature_interactions(features, names)
%FEATURE_INTERACTIONS 为模型上限增加两项有明确金融含义的非线性变换。
%
% 仅使用白名单里的压力、关注度和流动性字段；缺失某字段时跳过对应变换，不发明替代值。
pressureIndex = find(names == "flowPressureBps", 1);
attentionIndex = find(names == "attentionPpm", 1);
stressIndex = find(names == "liquidityStressPpm", 1);
columns = {};
if ~isempty(pressureIndex)
    % 有符号平方根保留压力方向、压缩极端冲击的杠杆，降低少数尖峰支配系数。
    columns{end + 1} = sign(features(:, pressureIndex)) ...
        .* sqrt(abs(features(:, pressureIndex)));
end
if ~isempty(attentionIndex) && ~isempty(stressIndex)
    % 高关注度同时遇到高流动性压力时的放大效应，输入先归一化为比例。
    columns{end + 1} = ...
        (features(:, attentionIndex) / 1000000) ...
        .* (features(:, stressIndex) / 1000000);
end
if isempty(columns)
    nonlinear = zeros(size(features, 1), 0);
    return;
end
nonlinear = zeros(size(features, 1), numel(columns));
for index = 1:numel(columns)
    nonlinear(:, index) = columns{index};
end
end

function columns = comparison_columns()
%COMPARISON_COLUMNS 定义 director-level-comparison.csv 的稳定列顺序。
columns = { ...
    'model', 'level', 'horizonDays', 'featureCount', 'foldCount', ...
    'purgeDays', 'embargoDays', 'trainRows', 'validationRows', 'testRows', ...
    'testMaePpm', 'testRmsePpm', 'testCorrelation', ...
    'testDirectionalAccuracy', 'testBalancedDirectionalAccuracy', ...
    'trainMeanBaselineRmsePpm', 'rmseImprovementPpm'};
end

function add_internal_path()
%ADD_INTERNAL_PATH 顶层入口自动暴露 internal/ 共享实现。
root = fileparts(mfilename('fullpath'));
internalDir = fullfile(root, 'internal');
if exist(internalDir, 'dir')
    addpath(internalDir);
end
end
