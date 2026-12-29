function result = TOP_calibrate_underlying_model( ...
        csvPath, outputDir, ridgeLambda, varargin)
%TOP_CALIBRATE_UNDERLYING_MODEL 离线校准价格压力/参与者/流动性响应参数。
%
% 输入：
%   csvPath      回放或真实导出的训练 CSV，必须含压力、散户/机构流、流动性压力、
%                closingCleanMarkRaw、事件字段及若干 future_return_ppm_* 标签列
%   outputDir    结果目录；为空时写到 CSV 同级 underlying-calibration/
%   ridgeLambda  岭回归正则系数；有限非负，越大系数越保守
%   varargin     传给 TOP_walk_forward_folds 的切分选项（如 InitialTrainDays、MaxTrainDays）
%
% 输出文件：
%   coefficient-summary.csv  各周期原始单位系数、折统计与样本外指标
%   impulse-response.csv     事件后 0..60 天方向化累计价格响应
%   calibration.json         紧凑摘要；不内嵌大表
%
% 关键实现：
%   - 五个输入先转成无量纲比例（压力用基点、流量/流动性用 ppm 分数），使系数可跨周期比较；
%   - 每折由共享 sxb_train_internal_walk_forward_ridge 在 trainMask 上标准化并拟合，验证/测试不参与；
%   - 共享引擎返回的 beta 基于标准化特征，乘回 1/scale 后才是原始单位系数；
%   - 任一折样本不足或无法形成完整折时，该周期跳过而保留其他有效周期，不拼凑不完整折；
%   - 事件脉冲先建立每个 generation+instrument 的 dayId->mark 映射；同日冲突立即失败。
%
% 边界：输出只是离线候选参数，不写回 Rust、Java、Mod 设置或存档。

add_internal_path();
if nargin < 1
    error('SectorBourse:Training:InvalidInput', 'csvPath 为必填参数');
end
if nargin < 2 || isempty(outputDir) || strlength(string(outputDir)) == 0
    outputDir = fullfile(fileparts(csvPath), 'underlying-calibration');
end
if nargin < 3
    ridgeLambda = 100;
end
ridgeLambda = sxb_train_internal_validate_ridge_lambda(ridgeLambda);
outputDir = char(string(outputDir));

tableData = readtable(csvPath, 'VariableNamingRule', 'preserve');
required = [ ...
    "generationId", "instrumentId", "dayId", "closingCleanMarkRaw", ...
    "eventPressureBps", "eventCount", "retailFlowPpm", ...
    "institutionFlowPpm", "flowPressureBps", "liquidityStressPpm"];
sxb_train_internal_require_columns(tableData, required);

features = normalized_features(tableData);
horizons = [1, 2, 3, 5, 10, 20, 40, 60, 90, 120, 180, 240, 365];
rows = cell(0, numel(coefficient_columns()));
for horizon = horizons
    targetColumn = sprintf('future_return_ppm_%d', horizon);
    if ~ismember(targetColumn, string(tableData.Properties.VariableNames))
        continue;
    end
    target = sxb_train_internal_numeric_column(tableData, targetColumn);
    % 每个周期独立切折；长周期缺折不能借用短周期系数，也不把不同周期混拟合。
    [row, rawCoefficients] = fit_horizon( ...
        tableData, horizon, target, features, ridgeLambda, varargin);
    if ~isempty(row)
        rows(end + 1, :) = row; %#ok<AGROW>
        fprintf('horizon=%d pressureBeta=%.4f rmse=%.2f\n', ...
            horizon, rawCoefficients(1), row{13});
    end
end
if isempty(rows)
    error('SectorBourse:Training:NoCalibrationHorizons', ...
        '没有任何预测周期形成有效校准结果');
end
summary = cell2table(rows, 'VariableNames', coefficient_columns());

[impulse, halfLifeDays, halfLifeCensored, peakDay, peakResponse] = ...
    sxb_train_internal_impulse_response(tableData);

if ~exist(outputDir, 'dir')
    mkdir(outputDir);
end
writetable(summary, fullfile(outputDir, 'coefficient-summary.csv'));
writetable(impulse, fullfile(outputDir, 'impulse-response.csv'));

result = struct();
result.csvPath = char(csvPath);
result.ridgeLambda = ridgeLambda;
result.halfLifeDays = halfLifeDays;
result.halfLifeCensored = halfLifeCensored;
result.peakDay = peakDay;
result.peakDirectionalResponsePpm = peakResponse;
result.coefficients = summary;
sxb_train_internal_write_json( ...
    fullfile(outputDir, 'calibration.json'), ...
    rmfield(result, 'coefficients'));

fprintf('UNDERLYING_CALIBRATION=PASS rows=%d halfLife=%.2f censored=%d output=%s\n', ...
    height(summary), halfLifeDays, halfLifeCensored, outputDir);
end

function values = normalized_features(tableData)
%NORMALIZED_FEATURES 将原始单位转换为无量纲比例并构造压力×流动性交互项。
%
% 单位口径：
%   flowPressureBps / 10000  -> 每 1bp 压力对应的小数变化
%   retail/institution ppm  / 1e6 -> 参与流占总量比例
%   liquidityStressPpm / 1e6 -> 流动性压力占满值比例
% 这样五个系数可在同一数量级比较，并与后续生产参数合同保持一致。
values = struct();
values.pressureBps = ...
    sxb_train_internal_numeric_column(tableData, 'flowPressureBps') / 10000;
values.retailFraction = ...
    sxb_train_internal_numeric_column(tableData, 'retailFlowPpm') / 1000000;
values.institutionFraction = ...
    sxb_train_internal_numeric_column(tableData, 'institutionFlowPpm') / 1000000;
values.liquidityFraction = ...
    sxb_train_internal_numeric_column(tableData, 'liquidityStressPpm') / 1000000;
values.pressureLiquidity = ...
    values.pressureBps .* values.liquidityFraction;
values.matrix = [ ...
    values.pressureBps, values.retailFraction, ...
    values.institutionFraction, values.liquidityFraction, ...
    values.pressureLiquidity];
values.names = [ ...
    "pressurePpmPerBp", "retailPpmPerFlowFraction", ...
    "institutionPpmPerFlowFraction", "liquidityPpmPerFraction", ...
    "pressureLiquidityInteraction"];
end

function [row, rawCoefficients] = fit_horizon( ...
        tableData, horizon, target, features, ridgeLambda, splitOptions)
%FIT_HORIZON 在剔除缺失行后的数据上调用共享 walk-forward 引擎。
generation = string(tableData.generationId);
generation = generation(:);
dayId = sxb_train_internal_numeric_column(tableData, 'dayId');
valid = isfinite(target) & isfinite(dayId) ...
    & all(isfinite(features.matrix), 2) ...
    & ~ismissing(generation) & strlength(generation) > 0;
if nnz(valid) < 20
    row = {};
    rawCoefficients = [];
    return;
end
fitOptions = struct( ...
    'allowNoFolds', true, ...
    'includeRawCoefficients', true);
try
    fit = sxb_train_internal_walk_forward_ridge( ...
        features.matrix(valid, :), target(valid), ...
        generation(valid), dayId(valid), horizon, ridgeLambda, ...
        splitOptions, fitOptions);
catch failure
    if strcmp(failure.identifier, ...
            'SectorBourse:Training:InsufficientFold')
        % 该周期某一折样本不足时跳过整周期，避免只保留有利折造成选择偏差。
        row = {};
        rawCoefficients = [];
        return;
    end
    rethrow(failure);
end
if fit.foldCount == 0
    row = {};
    rawCoefficients = [];
    return;
end

rawCoefficients = fit.rawCoefficients;
metrics = sxb_train_internal_regression_metrics(fit.testActual, fit.testPrediction);
firstFold = fit.folds(1);
row = { ...
    horizon, fit.foldCount, firstFold.purgeDays, firstFold.embargoDays, ...
    fit.trainRows, fit.validationRows, fit.testRows, ...
    rawCoefficients(1), rawCoefficients(2), rawCoefficients(3), ...
    rawCoefficients(4), rawCoefficients(5), ...
    metrics.rmsePpm, metrics.correlation, ...
    metrics.balancedDirectionalAccuracy};
end

function columns = coefficient_columns()
%COEFFICIENT_COLUMNS 定义 coefficient-summary.csv 的固定列顺序。
columns = { ...
    'horizonDays', 'foldCount', 'purgeDays', 'embargoDays', ...
    'trainRows', 'validationRows', 'testRows', ...
    'pressurePpmPerBp', 'retailPpmPerFlowFraction', ...
    'institutionPpmPerFlowFraction', 'liquidityPpmPerFraction', ...
    'pressureLiquidityInteraction', 'testRmsePpm', 'testCorrelation', ...
    'testBalancedDirectionalAccuracy'};
end

function add_internal_path()
%ADD_INTERNAL_PATH 顶层入口自动暴露 internal/ 共享实现。
root = fileparts(mfilename('fullpath'));
internalDir = fullfile(root, 'internal');
if exist(internalDir, 'dir')
    addpath(internalDir);
end
end
