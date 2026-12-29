function result = TOP_plot_prediction_overlays( ...
        csvPath, horizonDays, outputDir, varargin)
%TOP_PLOT_PREDICTION_OVERLAYS 全公司联合训练后生成专业样本外预测诊断图与数据。
%
% 输入：
%   csvPath     导出的训练 CSV
%   horizonDays 预测未来多少天；预测点对应 anchorDay + horizonDays
%   outputDir   输出目录；为空时写到 CSV 同级 prediction-overlays/
%   varargin    支持：
%               'MaxCompanies', N           默认抽查 4 家
%               'InstrumentIds', ["id",...] 指定抽查公司
%               'RidgeLambda', value        默认 1000
%               其余名称/值对原样传给 TOP_walk_forward_folds（如 MaxTrainDays）
%
% 训练口径：
%   - 每个 generation 内把全部公司样本一起训练（pooled），不是一家公司一个模型；
%   - 每折标准化和岭回归只使用 trainMask，验证/测试不参与参数估计；
%   - 只导出 testMask 的样本外预测；预测价格 = 当前锚点价 * (1 + 预测收益率PPM/1e6)，
%     计算过程不读取未来真实价格；真实目标日价格仅用于画图对照与误差评估。
%
% 输出：
%   - 每家公司 PNG 四联诊断图：价格与预测、残差、校准散点、滚动 RMSE；
%   - 每家公司 PDF 矢量图与逐预测点 CSV；
%   - outputDir/overlay-summary.csv 与 overlay-summary.json 汇总所有抽查公司指标。
%
% 防泄漏：测试掩码由共享 sxb_train_internal_walk_forward_ridge 返回，图中所有橙色预测点都只来自
%         testMask；真实曲线可以绘制全历史，但从未进入预测计算。

add_internal_path();
if nargin < 2
    error('SectorBourse:Training:InvalidInput', ...
        'csvPath 和 horizonDays 为必填参数');
end
horizonDays = sxb_train_internal_validate_horizon(horizonDays);
if nargin < 3 || isempty(outputDir) || strlength(string(outputDir)) == 0
    outputDir = fullfile(fileparts(csvPath), 'prediction-overlays');
end
outputDir = char(string(outputDir));
[maxCompanies, requestedInstruments, ridgeLambda, splitOptions] = ...
    parse_options(varargin);

tableData = readtable(csvPath, 'VariableNamingRule', 'preserve');
targetColumn = sprintf('future_return_ppm_%d', horizonDays);
sxb_train_internal_require_columns(tableData, ...
    {'generationId', 'instrumentId', 'dayId', 'cleanMarkRaw', targetColumn});
featureNames = sxb_train_internal_existing_columns( ...
    tableData, TOP_training_feature_columns().all);

generation = string(tableData.generationId);
generation = generation(:);
instrument = string(tableData.instrumentId);
instrument = instrument(:);
dayId = sxb_train_internal_numeric_column(tableData, 'dayId');
mark = sxb_train_internal_numeric_column(tableData, 'cleanMarkRaw');
target = sxb_train_internal_numeric_column(tableData, targetColumn);
[features, finiteFeatures] = ...
    sxb_train_internal_feature_matrix(tableData, featureNames);

identityValid = isfinite(dayId) & isfinite(mark) & mark > 0 ...
    & ~ismissing(generation) & strlength(generation) > 0 ...
    & ~ismissing(instrument) & strlength(instrument) > 0;
observedDays = unique(dayId(identityValid));
featureValid = identityValid & finiteFeatures;
labelValid = featureValid & isfinite(target);
if ~any(labelValid)
    error('SectorBourse:Training:InsufficientSamples', ...
        '没有任何特征、标签、日期和标的都完整的样本');
end
selectedInstruments = choose_instruments( ...
    instrument, labelValid, requestedInstruments, maxCompanies);

% 共享引擎在过滤后的对齐向量上切折；testIndices 再映射回原始 CSV 行号。
filteredIndices = find(labelValid);
fitOptions = struct( ...
    'allowNoFolds', false, ...
    'includeRawCoefficients', false);
fit = sxb_train_internal_walk_forward_ridge( ...
    features(labelValid, :), target(labelValid), ...
    generation(labelValid), dayId(labelValid), ...
    horizonDays, ridgeLambda, splitOptions, fitOptions);
originalTestIndices = filteredIndices(fit.testIndices);

prediction = struct();
prediction.generation = generation(originalTestIndices);
prediction.instrument = instrument(originalTestIndices);
prediction.anchorDay = dayId(originalTestIndices);
prediction.day = dayId(originalTestIndices) + horizonDays;
prediction.anchorPrice = mark(originalTestIndices);
prediction.predictedReturnPpm = fit.testPrediction;
prediction.predictedPrice = ...
    prediction.anchorPrice .* (1 + fit.testPrediction / 1000000);
prediction.foldIndex = fit.testFoldIndex;
prediction.foldCount = fit.foldCount;

if ~exist(outputDir, 'dir')
    mkdir(outputDir);
end
datasetContext = struct( ...
    'observedStartDay', min(observedDays), ...
    'observedEndDay', max(observedDays), ...
    'observedDayCount', numel(observedDays), ...
    'totalCompanies', numel(unique(instrument(labelValid))), ...
    'labeledRowCount', nnz(labelValid), ...
    'totalPredictionPoints', numel(originalTestIndices), ...
    'totalPredictionTargetDays', numel(unique(prediction.day)));
cohortSummary = sxb_train_internal_cohort_dashboard( ...
    prediction, generation, instrument, dayId, mark, ...
    observedDays, datasetContext.labeledRowCount, ...
    horizonDays, numel(featureNames), outputDir);
results = struct( ...
    'instrumentId', {}, 'pngPath', {}, 'pdfPath', {}, ...
    'pointsCsvPath', {}, 'testPointCount', {}, 'foldCount', {}, ...
    'featureCount', {}, 'metrics', {});
summaryRows = cell(0, 12);
for companyIndex = 1:numel(selectedInstruments)
    selected = selectedInstruments(companyIndex);
    actualMask = identityValid & instrument == selected;
    companyResult = sxb_train_internal_company_dashboard( ...
        selected, dayId(actualMask), mark(actualMask), prediction, ...
        horizonDays, outputDir, numel(featureNames), datasetContext, ...
        companyIndex, numel(selectedInstruments));
    if isempty(results)
        results = companyResult;
    else
        results(end + 1) = companyResult; %#ok<AGROW>
    end
    summaryRows(end + 1, :) = { ... %#ok<AGROW>
        string(companyResult.instrumentId), ...
        companyResult.testPointCount, companyResult.foldCount, ...
        companyResult.featureCount, ...
        companyResult.metrics.rmsePpm, companyResult.metrics.maePpm, ...
        companyResult.metrics.correlation, ...
        companyResult.metrics.directionalAccuracy, ...
        companyResult.metrics.balancedDirectionalAccuracy, ...
        string(companyResult.pngPath), string(companyResult.pdfPath), ...
        string(companyResult.pointsCsvPath)};
end

summaryNames = { ...
    'instrumentId', 'testPointCount', 'foldCount', 'featureCount', ...
    'rmsePpm', 'maePpm', 'correlation', 'directionalAccuracy', ...
    'balancedDirectionalAccuracy', 'pngPath', 'pdfPath', 'pointsCsvPath'};
summaryTable = cell2table(summaryRows, 'VariableNames', summaryNames);
summaryCsvPath = fullfile(outputDir, 'overlay-summary.csv');
writetable(summaryTable, summaryCsvPath);

result = struct();
result.csvPath = char(csvPath);
result.horizonDays = horizonDays;
result.featureNames = featureNames;
result.companies = results;
result.datasetCoverage = datasetContext;
result.cohortSummary = cohortSummary;
result.summaryCsvPath = summaryCsvPath;
result.trainingScope = 'ALL_COMPANIES_POOLED_PER_FOLD';
result.foldCount = fit.foldCount;
result.evaluationPolicy = 'ONLY_TEST_MASK_PREDICTIONS_WITH_TARGET_DAY_ACTUALS';
summaryJsonPath = fullfile(outputDir, 'overlay-summary.json');
result.summaryJsonPath = summaryJsonPath;
sxb_train_internal_write_json(summaryJsonPath, result);
end

function selected = choose_instruments(instrument, labelValid, requested, maximum)
%CHOOSE_INSTRUMENTS 按显式请求或有效样本量稳定选择抽查公司。
available = unique(instrument(labelValid));
if ~isempty(requested)
    selected = strings(1, 0);
    for index = 1:numel(requested)
        if any(available == requested(index))
            selected(end + 1) = requested(index); %#ok<AGROW>
        else
            error('SectorBourse:Training:UnknownInstrument', ...
                'CSV 中没有指定公司：%s', requested(index));
        end
    end
    return;
end

counts = zeros(numel(available), 1);
for index = 1:numel(available)
    counts(index) = nnz(labelValid & instrument == available(index));
end
ranking = table(string(available), counts, ...
    'VariableNames', {'instrument', 'sampleCount'});
ranking = sortrows(ranking, {'sampleCount', 'instrument'}, ...
    {'descend', 'ascend'});
selected = ranking.instrument(1:min(maximum, height(ranking)))';
end

function [maxCompanies, requestedInstruments, ridgeLambda, splitOptions] = ...
        parse_options(arguments)
%PARSE_OPTIONS 严格解析本函数选项，并把未知名称/值对交给 TOP_walk_forward_folds。
maxCompanies = 4;
requestedInstruments = strings(1, 0);
ridgeLambda = 1000;
splitOptions = {};
if mod(numel(arguments), 2) ~= 0
    error('SectorBourse:Training:InvalidInput', ...
        '可选参数必须为名称/值对');
end
for index = 1:2:numel(arguments)
    if ~(ischar(arguments{index}) || isstring(arguments{index}))
        error('SectorBourse:Training:InvalidInput', ...
            '可选参数名必须是 char 或 string');
    end
    name = lower(char(string(arguments{index})));
    value = arguments{index + 1};
    switch name
        case 'maxcompanies'
            if ~isnumeric(value) || ~isscalar(value) || ~isfinite(value) ...
                    || value < 1 || value ~= floor(value)
                error('SectorBourse:Training:InvalidInput', ...
                    'MaxCompanies 必须是正整数');
            end
            maxCompanies = double(value);
        case 'instrumentids'
            if isempty(value)
                error('SectorBourse:Training:InvalidInput', ...
                    'InstrumentIds 不能为空');
            end
            requestedInstruments = string(value);
            if any(ismissing(requestedInstruments)) ...
                    || any(strlength(requestedInstruments) == 0)
                error('SectorBourse:Training:InvalidInput', ...
                    'InstrumentIds 不能包含空或缺失值');
            end
            requestedInstruments = unique(requestedInstruments, 'stable');
        case 'ridgelambda'
            ridgeLambda = sxb_train_internal_validate_ridge_lambda(value);
        otherwise
            splitOptions(end + 1:end + 2) = ...
                {arguments{index}, arguments{index + 1}}; %#ok<AGROW>
    end
end
ridgeLambda = sxb_train_internal_validate_ridge_lambda(ridgeLambda);
end

function add_internal_path()
%ADD_INTERNAL_PATH 顶层入口自动暴露 internal/ 共享实现。
root = fileparts(mfilename('fullpath'));
internalDir = fullfile(root, 'internal');
if exist(internalDir, 'dir')
    addpath(internalDir);
end
end
