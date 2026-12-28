function result = plot_prediction_overlays(csvPath, horizonDays, outputDir, varargin)
%PLOT_PREDICTION_OVERLAYS 全公司联合训练后，抽取若干公司绘制真实/预测叠加图。
%
% 输入：
%   csvPath     导出的训练 CSV
%   horizonDays 预测未来多少天；预测点对应 anchorDay + horizonDays
%   outputDir   PNG 输出目录
%   varargin    支持：
%               'MaxCompanies', N           默认抽查 4 家
%               'InstrumentIds', ["id",...] 指定抽查公司
%               'RidgeLambda', value        默认 10
%               其余名称/值对传给 walk_forward_folds（如 MaxTrainDays）
%
% 口径：
%   - 模型训练使用 CSV 中当前 generation 下所有已有公司的样本，不是一家公司一个模型；
%   - 每折标准化均值和尺度只由 trainMask 计算，岭回归只拟合 trainMask；
%   - 只绘制 testMask 的样本外预测；未来真实价格只用于真实曲线和画图后对照；
%   - 预测价格 = 当前可观察锚点价格 * (1 + 模型预测收益率PPM / 1e6)，
%     预测计算本身不读取未来真实价格。

if nargin < 3 || strlength(string(outputDir)) == 0
    outputDir = fullfile(fileparts(csvPath), 'prediction-overlays');
end
if ~isscalar(horizonDays) || horizonDays <= 0 || horizonDays > 365
    error('horizonDays 必须在 1..365 之间');
end

%% 1. 读取数据与白名单特征
[maxCompanies, requestedInstruments, ridgeLambda, splitOptions] = ...
    parse_options(varargin);
tableData = readtable(csvPath, 'VariableNamingRule', 'preserve');
targetColumn = sprintf('future_return_ppm_%d', horizonDays);
require_columns(tableData, ...
    {'generationId', 'instrumentId', 'dayId', 'cleanMarkRaw', targetColumn});

featureNames = existing_feature_columns(tableData, training_feature_columns().all);
generation = string(tableData.generationId);
instrument = string(tableData.instrumentId);
dayId = training_numeric_column(tableData, 'dayId');
mark = training_numeric_column(tableData, 'cleanMarkRaw');
target = training_numeric_column(tableData, targetColumn);
features = zeros(height(tableData), numel(featureNames));
for index = 1:numel(featureNames)
    features(:, index) = ...
        training_numeric_column(tableData, featureNames(index));
end

identityValid = isfinite(dayId) & mark > 0 ...
    & strlength(generation) > 0 & strlength(instrument) > 0;
featureValid = identityValid & all(isfinite(features), 2);
labelValid = featureValid & isfinite(target);
if ~any(labelValid)
    error('没有任何特征和标签都完整的样本');
end

selectedInstruments = choose_instruments( ...
    instrument, labelValid, requestedInstruments, maxCompanies);

%% 2. 全公司联合拟合每个时间折，只在 testMask 生成预测
prediction = fit_pooled_predictions( ...
    generation, instrument, dayId, mark, features, target, ...
    labelValid, horizonDays, ridgeLambda, splitOptions);

%% 3. 为抽查公司绘制真实价格与样本外预测价格
if ~exist(outputDir, 'dir')
    mkdir(outputDir);
end
results = struct( ...
    'instrumentId', {}, 'pngPath', {}, ...
    'testPointCount', {}, 'foldCount', {}, 'featureCount', {});
for companyIndex = 1:numel(selectedInstruments)
    selected = selectedInstruments(companyIndex);
    actualMask = identityValid & instrument == selected;
    companyResult = plot_company_overlay( ...
        selected, dayId(actualMask), mark(actualMask), prediction, ...
        horizonDays, outputDir, numel(featureNames));
    results(end + 1) = companyResult; %#ok<AGROW>
end

result = struct();
result.csvPath = char(csvPath);
result.horizonDays = horizonDays;
result.featureNames = featureNames;
result.companies = results;
result.trainingScope = 'ALL_COMPANIES_POOLED_PER_FOLD';
end

function prediction = fit_pooled_predictions( ...
        generation, instrument, dayId, mark, features, target, ...
        labelValid, horizonDays, ridgeLambda, splitOptions)
%FIT_POOLED_PREDICTIONS 按 generation 切折，但每折把该 generation 所有公司一起训练。
try
    folds = walk_forward_folds( ...
        generation(labelValid), dayId(labelValid), horizonDays, splitOptions{:});
catch failure
    if strcmp(failure.identifier, 'SectorBourse:Training:NoFolds')
        error('数据不足以形成完整时间折：%s', failure.message);
    end
    rethrow(failure);
end

predictedGeneration = strings(0, 1);
predictedInstrument = strings(0, 1);
predictedDay = zeros(0, 1);
predictedPrice = zeros(0, 1);
usedFolds = 0;
for foldIndex = 1:numel(folds)
    fold = folds(foldIndex);
    generationMask = generation == fold.generation & labelValid;
    trainMask = generationMask ...
        & dayId >= fold.trainStart & dayId <= fold.trainEnd;
    testMask = generationMask ...
        & dayId >= fold.testStart & dayId <= fold.testEnd;
    if nnz(trainMask) < 10 || nnz(testMask) < 1
        continue;
    end

    % 全公司联合训练：标准化和系数都只使用当前折 trainMask。
    [scaled, ~, ~] = training_standardize(features, trainMask);
    [coefficients, intercept] = training_ridge_fit( ...
        scaled(trainMask, :), target(trainMask), ridgeLambda);
    predictedReturnPpm = intercept + scaled(testMask, :) * coefficients;
    anchorMarks = mark(testMask);
    % 预测价格只读取当前锚点价格与预测收益率，不读取未来真实价格。
    testPredictedPrices = anchorMarks .* (1 + predictedReturnPpm / 1000000);
    targetDays = dayId(testMask) + horizonDays;
    predictedGeneration = [predictedGeneration; generation(testMask)]; %#ok<AGROW>
    predictedInstrument = [predictedInstrument; instrument(testMask)]; %#ok<AGROW>
    predictedDay = [predictedDay; targetDays]; %#ok<AGROW>
    predictedPrice = [predictedPrice; testPredictedPrices]; %#ok<AGROW>
    usedFolds = usedFolds + 1;
end
if usedFolds == 0
    error('没有形成可用的训练/测试折');
end

prediction = struct( ...
    'generation', predictedGeneration, ...
    'instrument', predictedInstrument, ...
    'day', predictedDay, ...
    'price', predictedPrice, ...
    'foldCount', usedFolds);
end

function companyResult = plot_company_overlay( ...
        instrumentId, actualDays, actualMarks, prediction, ...
        horizonDays, outputDir, featureCount)
%PLOT_COMPANY_OVERLAY 绘制单家公司真实曲线和联合模型的测试折预测曲线。
[actualDays, order] = sort(actualDays(:));
actualMarks = actualMarks(order);
[actualDays, firstIndex] = unique(actualDays, 'first');
actualMarks = actualMarks(firstIndex);

actualByDay = containers.Map('KeyType', 'double', 'ValueType', 'double');
for index = 1:numel(actualDays)
    actualByDay(actualDays(index)) = actualMarks(index);
end

predMask = prediction.instrument == instrumentId;
predictedDays = prediction.day(predMask);
predictedPrices = prediction.price(predMask);
keep = false(size(predictedDays));
for index = 1:numel(predictedDays)
    % 真实价格只用于判断目标日是否存在以及最终对照绘制，不参与预测计算。
    keep(index) = isKey(actualByDay, predictedDays(index));
end
predictedDays = predictedDays(keep);
predictedPrices = predictedPrices(keep);
if isempty(predictedDays)
    error('公司 %s 没有可绘制的样本外预测点', instrumentId);
end
[predictedDays, order] = sort(predictedDays);
predictedPrices = predictedPrices(order);
[predictedDays, lastIndex] = unique(predictedDays, 'last');
predictedPrices = predictedPrices(lastIndex);

fig = figure('Visible', 'off', 'Color', 'w', 'Position', [100, 100, 1200, 560]);
cleanup = onCleanup(@() close(fig)); %#ok<NASGU>
plot(actualDays, actualMarks, '-', ...
    'Color', [0.15, 0.35, 0.72], 'LineWidth', 1.6);
hold on;
plot(predictedDays, predictedPrices, '--', ...
    'Color', [0.90, 0.32, 0.05], 'LineWidth', 1.8);
grid on;
xlabel('Game day');
ylabel('Clean mark price');
title(sprintf('%s — %d-day pooled out-of-sample forecast vs actual', ...
    instrumentId, horizonDays), 'Interpreter', 'none');
legend({'Actual clean mark', 'Pooled out-of-sample predicted price'}, ...
    'Location', 'best');
hold off;

pngPath = fullfile(outputDir, sprintf('overlay-%s-h%d.png', ...
    safe_file_token(instrumentId), horizonDays));
if exist('exportgraphics', 'file') == 2
    exportgraphics(fig, pngPath, 'Resolution', 150);
else
    print(fig, '-dpng', '-r150', pngPath);
end

companyResult = struct( ...
    'instrumentId', char(instrumentId), ...
    'pngPath', char(pngPath), ...
    'testPointCount', numel(predictedDays), ...
    'foldCount', prediction.foldCount, ...
    'featureCount', featureCount);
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
            error('CSV 中没有指定公司：%s', requested(index));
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
ranking = sortrows(ranking, {'sampleCount', 'instrument'}, {'descend', 'ascend'});
selected = ranking.instrument(1:min(maximum, height(ranking)))';
end

function [maxCompanies, requestedInstruments, ridgeLambda, splitOptions] = ...
        parse_options(arguments)
%PARSE_OPTIONS 分离本函数选项与 walk_forward_folds 选项。
maxCompanies = 4;
requestedInstruments = strings(1, 0);
ridgeLambda = 10;
splitOptions = {};
if mod(numel(arguments), 2) ~= 0
    error('可选参数必须为名称/值对');
end
for index = 1:2:numel(arguments)
    name = lower(char(string(arguments{index})));
    value = arguments{index + 1};
    switch name
        case 'maxcompanies'
            maxCompanies = double(value);
        case 'instrumentids'
            requestedInstruments = string(value);
        case 'ridgelambda'
            ridgeLambda = double(value);
        otherwise
            splitOptions(end + 1:end + 2) = ...
                {arguments{index}, arguments{index + 1}}; %#ok<AGROW>
    end
end
if ~isscalar(maxCompanies) || ~isfinite(maxCompanies) ...
        || maxCompanies < 1 || maxCompanies ~= floor(maxCompanies)
    error('MaxCompanies 必须是正整数');
end
if ~isscalar(ridgeLambda) || ~isfinite(ridgeLambda) || ridgeLambda < 0
    error('RidgeLambda 必须是有限非负数');
end
end

function names = existing_feature_columns(tableData, candidates)
%EXISTING_FEATURE_COLUMNS 只取 CSV 中真实存在且在白名单内的特征列。
available = string(tableData.Properties.VariableNames);
names = strings(1, 0);
for index = 1:numel(candidates)
    candidate = string(candidates(index));
    if ismember(candidate, available)
        names(end + 1) = candidate; %#ok<AGROW>
    end
end
if isempty(names)
    error('CSV 中没有受支持的特征列');
end
end

function require_columns(tableData, required)
%REQUIRE_COLUMNS 检查画图与预测所需字段。
available = string(tableData.Properties.VariableNames);
for index = 1:numel(required)
    if ~ismember(string(required{index}), available)
        error('CSV 缺少必需列 %s', required{index});
    end
end
end

function token = safe_file_token(value)
%SAFE_FILE_TOKEN 把 instrumentId 转成跨平台安全文件名片段。
token = regexprep(char(string(value)), '[^A-Za-z0-9._-]', '_');
if isempty(token)
    token = 'company';
end
end
