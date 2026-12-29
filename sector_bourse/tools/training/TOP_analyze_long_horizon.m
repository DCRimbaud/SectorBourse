function result = TOP_analyze_long_horizon( ...
        csvPath, horizonDays, outputDir, ridgeLambda, varargin)
%TOP_ANALYZE_LONG_HORIZON 使用导出的训练 CSV 做离线岭回归与事件响应分析。
%
% 输入：
%   csvPath      导出的带标签训练 CSV；必须包含目标收益、dayId、generationId 及至少一列白名单特征
%   horizonDays  预测未来天数，必须为 1..365 的有限整数
%   outputDir    结果目录；为空时写到 CSV 同级 analysis-<horizon>/
%   ridgeLambda  岭回归正则系数，有限非负；0 表示普通最小二乘
%   varargin     名称/值对，原样传给 TOP_walk_forward_folds（如 InitialTrainDays、MaxTrainDays、PurgeDays）
%
% 输出 result：
%   rowCount/foldCount、验证与测试聚合指标、训练均值/零基线、逐折系数与折指标、事件响应表。
%   同时写出 coefficients/fold-metrics/fold-boundaries/event-response CSV 与 metrics JSON。
%
% 数据流与不变量：
%   1. 只从白名单选择实际存在特征；标签、标识符和未知 Mod 字段不会进入模型；
%   2. 特征或目标缺失/非有限/空 generation 的行整行丢弃，缺失值绝不当成 0；
%   3. 标准化参数和岭回归系数只在当前折 trainMask 拟合，验证/测试只做前向计算；
%   4. 事件响应先按 generation+dayId 去横截面均值，再按压力方向分桶，避免不同战役同日串组。
%
% 边界：仅做离线统计，不读取游戏运行态、不修改存档/Rust 状态或 Mod 参数，也不依赖
%       Statistics and Machine Learning Toolbox。

add_internal_path();
if nargin < 2
    error('SectorBourse:Training:InvalidInput', ...
        'csvPath 和 horizonDays 为必填参数');
end
if nargin < 3 || isempty(outputDir) || strlength(string(outputDir)) == 0
    outputDir = fullfile(fileparts(csvPath), sprintf('analysis-%d', horizonDays));
end
if nargin < 4
    ridgeLambda = 1000;
end
horizonDays = sxb_train_internal_validate_horizon(horizonDays);
ridgeLambda = sxb_train_internal_validate_ridge_lambda(ridgeLambda);
outputDir = char(string(outputDir));

tableData = readtable(csvPath, 'VariableNamingRule', 'preserve');
targetColumn = sprintf('future_return_ppm_%d', horizonDays);
sxb_train_internal_require_columns(tableData, ...
    {targetColumn, 'dayId', 'generationId'});
featureNames = sxb_train_internal_existing_columns( ...
    tableData, TOP_training_feature_columns().all);

generation = string(tableData.generationId);
generation = generation(:);
dayId = sxb_train_internal_numeric_column(tableData, 'dayId');
target = sxb_train_internal_numeric_column(tableData, targetColumn);
[featureMatrix, finiteFeatures] = ...
    sxb_train_internal_feature_matrix(tableData, featureNames);

% 只有当前日特征、标签、日期和序列身份全部有效才参与模型；缺失标签不是零收益。
valid = isfinite(dayId) & isfinite(target) & finiteFeatures ...
    & ~ismissing(generation) & strlength(generation) > 0;
if nnz(valid) < 20
    error('SectorBourse:Training:InsufficientSamples', ...
        '过滤缺失后至少需要 20 个完整观测样本，实际为 %d', nnz(valid));
end
generation = generation(valid);
dayId = dayId(valid);
target = target(valid);
featureMatrix = featureMatrix(valid, :);

fitOptions = struct( ...
    'allowNoFolds', false, ...
    'includeRawCoefficients', false);
fit = sxb_train_internal_walk_forward_ridge( ...
    featureMatrix, target, generation, dayId, ...
    horizonDays, ridgeLambda, varargin, fitOptions);
evaluation = summarize_fit(fit, featureNames);
eventTable = sxb_train_internal_event_response(tableData, horizonDays);
result = build_result( ...
    csvPath, horizonDays, ridgeLambda, size(featureMatrix, 1), ...
    featureNames, fit, evaluation, eventTable);

write_outputs(outputDir, horizonDays, result);
print_summary(horizonDays, result, outputDir);
end

function evaluation = summarize_fit(fit, featureNames)
%SUMMARIZE_FIT 把共享拟合引擎结果整理为分析脚本需要的聚合表和逐折表。
validationMetrics = sxb_train_internal_regression_metrics( ...
    fit.validationActual, fit.validationPrediction);
testMetrics = sxb_train_internal_regression_metrics( ...
    fit.testActual, fit.testPrediction);
testMeanBaseline = sxb_train_internal_regression_metrics( ...
    fit.testActual, fit.testMeanPrediction);
testZeroBaseline = sxb_train_internal_regression_metrics( ...
    fit.testActual, fit.testZeroPrediction);

coefficientRows = cell(0, 3);
foldMetricRows = cell(fit.foldCount, 14);
for index = 1:fit.foldCount
    current = fit.foldResults(index);
    fold = current.fold;
    coefficients = current.standardizedCoefficients;
    for featureIndex = 1:numel(featureNames)
        coefficientRows(end + 1, :) = { ... %#ok<AGROW>
            fold.foldIndex, featureNames(featureIndex), ...
            coefficients(featureIndex)};
    end
    foldValidation = sxb_train_internal_regression_metrics( ...
        fit.validationActual(fit.validationFoldIndex == fold.foldIndex), ...
        fit.validationPrediction(fit.validationFoldIndex == fold.foldIndex));
    foldTest = sxb_train_internal_regression_metrics( ...
        fit.testActual(fit.testFoldIndex == fold.foldIndex), ...
        fit.testPrediction(fit.testFoldIndex == fold.foldIndex));
    foldMetricRows(index, :) = { ...
        fold.foldIndex, string(fold.generation), ...
        current.trainCount, current.validationCount, current.testCount, ...
        fold.trainStart, fold.trainEnd, ...
        fold.validationStart, fold.validationEnd, ...
        fold.testStart, fold.testEnd, ...
        foldValidation.rmsePpm, foldTest.rmsePpm, ...
        foldTest.balancedDirectionalAccuracy};
end

evaluation = struct();
evaluation.trainRows = fit.trainRows;
evaluation.validationRows = fit.validationRows;
evaluation.testRows = fit.testRows;
evaluation.validation = validationMetrics;
evaluation.test = testMetrics;
evaluation.testTrainMeanBaseline = testMeanBaseline;
evaluation.testZeroBaseline = testZeroBaseline;
evaluation.coefficients = cell2table(coefficientRows, 'VariableNames', ...
    {'foldIndex', 'feature', 'standardizedCoefficient'});
evaluation.foldMetrics = cell2table(foldMetricRows, 'VariableNames', ...
    {'foldIndex', 'generation', 'trainRows', 'validationRows', 'testRows', ...
     'trainStart', 'trainEnd', 'validationStart', 'validationEnd', ...
     'testStart', 'testEnd', 'validationRmsePpm', 'testRmsePpm', ...
     'testBalancedDirectionalAccuracy'});
end

function result = build_result( ...
        csvPath, horizonDays, ridgeLambda, rowCount, ...
        featureNames, fit, evaluation, eventTable)
%BUILD_RESULT 组装稳定、可序列化且不依赖调用方局部变量的结果结构。
firstFold = fit.folds(1);
result = struct();
result.csvPath = char(csvPath);
result.horizonDays = horizonDays;
result.ridgeLambda = ridgeLambda;
result.rowCount = rowCount;
result.foldCount = fit.foldCount;
result.purgeDays = firstFold.purgeDays;
result.embargoDays = firstFold.embargoDays;
result.trainRows = evaluation.trainRows;
result.validationRows = evaluation.validationRows;
result.testRows = evaluation.testRows;
result.folds = fit.folds;
result.config = struct( ...
    'horizonDays', firstFold.horizonDays, ...
    'purgeDays', firstFold.purgeDays, ...
    'embargoDays', firstFold.embargoDays, ...
    'maxTrainDays', firstFold.maxTrainDays);
result.features = featureNames;
result.validation = evaluation.validation;
result.test = evaluation.test;
result.testTrainMeanBaseline = evaluation.testTrainMeanBaseline;
result.testZeroBaseline = evaluation.testZeroBaseline;
result.testImprovement = improvement_summary( ...
    evaluation.testTrainMeanBaseline, evaluation.test);
result.coefficients = evaluation.coefficients;
result.foldMetrics = evaluation.foldMetrics;
result.eventResponse = eventTable;
end

function improvement = improvement_summary(baseline, candidate)
%IMPROVEMENT_SUMMARY 计算候选模型相对训练均值基线的正向改进量；正值代表更好。
improvement = struct();
improvement.rmsePpm = baseline.rmsePpm - candidate.rmsePpm;
improvement.maePpm = baseline.maePpm - candidate.maePpm;
improvement.directionalAccuracy = ...
    candidate.directionalAccuracy - baseline.directionalAccuracy;
improvement.balancedDirectionalAccuracy = ...
    candidate.balancedDirectionalAccuracy - baseline.balancedDirectionalAccuracy;
improvement.correlation = candidate.correlation;
end

function write_outputs(outputDir, horizonDays, result)
%WRITE_OUTPUTS 写出逐折证据与摘要；JSON 使用原子替换避免留下截断文件。
if ~exist(outputDir, 'dir')
    mkdir(outputDir);
end
writetable(result.coefficients, ...
    fullfile(outputDir, sprintf('coefficients-%d.csv', horizonDays)));
writetable(result.foldMetrics, ...
    fullfile(outputDir, sprintf('fold-metrics-%d.csv', horizonDays)));
writetable(struct2table(result.folds), ...
    fullfile(outputDir, sprintf('fold-boundaries-%d.csv', horizonDays)));
writetable(result.eventResponse, ...
    fullfile(outputDir, sprintf('event-response-%d.csv', horizonDays)));

metrics = rmfield(result, {'coefficients', 'foldMetrics', 'eventResponse'});
sxb_train_internal_write_json( ...
    fullfile(outputDir, sprintf('metrics-%d.json', horizonDays)), metrics);
end

function print_summary(horizonDays, result, outputDir)
%PRINT_SUMMARY 在命令行输出一行关键结果，便于批量实验日志检索。
fprintf('horizon=%d rows=%d folds=%d train=%d validation=%d test=%d\n', ...
    horizonDays, result.rowCount, result.foldCount, ...
    result.trainRows, result.validationRows, result.testRows);
fprintf('test RMSE=%.4f ppm direction=%.4f\n', ...
    result.test.rmsePpm, result.test.directionalAccuracy);
fprintf('output=%s\n', outputDir);
end

function add_internal_path()
%ADD_INTERNAL_PATH 顶层入口自动暴露 internal/ 共享实现，调用方只需 addpath 顶层目录。
root = fileparts(mfilename('fullpath'));
internalDir = fullfile(root, 'internal');
if exist(internalDir, 'dir')
    addpath(internalDir);
end
end

