function result = sxb_train_internal_walk_forward_ridge( ...
        featureMatrix, target, generation, dayId, horizonDays, ...
        ridgeLambda, splitOptions, options)
%TRAINING_WALK_FORWARD_RIDGE 统一的 walk-forward 岭回归训练与样本外预测引擎。
%
% 职责：
%   所有 MATLAB 实验入口共享同一套逐折训练流程：按 generation/dayId 切折、仅在当前折
%   trainMask 上拟合标准化参数与岭回归、在 validation/test 行上生成预测，并返回逐折明细。
%   分析、参数校准、档位比较和预测叠加图只负责组织各自输入输出，不再各写一份训练循环。
%
% 输入（除 splitOptions/options 外均为已经对齐且过滤掉缺失的列向量/矩阵）：
%   featureMatrix   N x F 数值特征矩阵
%   target          N x 1 未来收益目标（PPM）
%   generation      N x 1 序列/战役标识；不同标识绝不混成一折
%   dayId           N x 1 非负整数观察日
%   horizonDays     1..365 的预测周期
%   ridgeLambda     有限非负岭回归系数
%   splitOptions    cell 名称/值对，原样传给 TOP_walk_forward_folds
%   options         可选 struct：
%                     allowNoFolds          默认 false；无完整折时返回空结果而非报错
%                     includeRawCoefficients 默认 true；计算反标准化后的平均原始系数
%
% 输出 result：
%   folds/foldResults      折边界与每折索引、预测、标准化系数、截距、原始单位系数
%   validation/test 汇总   validationIndices、testIndices、对应真实值与预测值、均值基线
%   trainRows/validationRows/testRows、testFoldIndex、rawCoefficients 等统计字段
%
% 防泄漏不变量：
%   1. sxb_train_internal_standardize 只能读取 trainMask；
%   2. sxb_train_internal_ridge_fit 只能读取 trainMask 特征与目标；
%   3. validation/test 只允许使用已拟合的 center/scale/系数做前向预测；
%   4. 若任一折训练少于 10 行或验证/测试为空，立即失败，不悄悄删折改变实验口径。

if nargin < 7
    error('SectorBourse:Training:InvalidInput', ...
        '至少需要 features/target/generation/dayId/horizonDays/ridgeLambda/splitOptions');
end
if nargin < 8
    options = struct();
end
if ~isstruct(options) || ~isscalar(options)
    error('SectorBourse:Training:InvalidInput', ...
        'options 必须是标量 struct');
end
defaults = struct( ...
    'allowNoFolds', false, ...
    'includeRawCoefficients', true);
allowed = fieldnames(defaults);
optionNames = fieldnames(options);
for index = 1:numel(optionNames)
    if ~any(strcmp(optionNames{index}, allowed))
        error('SectorBourse:Training:InvalidInput', ...
            'sxb_train_internal_walk_forward_ridge 未知选项 %s', optionNames{index});
    end
end
for index = 1:numel(allowed)
    name = allowed{index};
    if ~isfield(options, name)
        options.(name) = defaults.(name);
    end
end
if ~islogical(options.allowNoFolds) || ~isscalar(options.allowNoFolds)
    error('SectorBourse:Training:InvalidInput', ...
        'allowNoFolds 必须是 logical 标量');
end
if ~islogical(options.includeRawCoefficients) ...
        || ~isscalar(options.includeRawCoefficients)
    error('SectorBourse:Training:InvalidInput', ...
        'includeRawCoefficients 必须是 logical 标量');
end

featureMatrix = double(featureMatrix);
target = double(target(:));
generation = string(generation);
generation = generation(:);
dayId = double(dayId(:));
horizonDays = sxb_train_internal_validate_horizon(horizonDays);
ridgeLambda = sxb_train_internal_validate_ridge_lambda(ridgeLambda);
if isempty(featureMatrix)
    featureMatrix = zeros(0, 0);
end
if ndims(featureMatrix) ~= 2
    error('SectorBourse:Training:InvalidInput', ...
        'featureMatrix 必须是二维矩阵');
end
rowCount = size(featureMatrix, 1);
featureCount = size(featureMatrix, 2);
if numel(target) ~= rowCount || numel(generation) ~= rowCount ...
        || numel(dayId) ~= rowCount
    error('SectorBourse:Training:InvalidInput', ...
        '特征、目标、generation 与 dayId 行数必须一致');
end
if any(~isfinite(featureMatrix), 'all') || any(~isfinite(target)) ...
        || any(~isfinite(dayId)) || any(strlength(generation) == 0)
    error('SectorBourse:Training:InvalidInput', ...
        '训练输入必须先过滤缺失、非有限值和空 generation');
end
if ~iscell(splitOptions)
    error('SectorBourse:Training:InvalidInput', ...
        'splitOptions 必须是 cell 名称/值对');
end

try
    folds = TOP_walk_forward_folds( ...
        generation, dayId, horizonDays, splitOptions{:});
catch failure
    if options.allowNoFolds && strcmp( ...
            failure.identifier, 'SectorBourse:Training:NoFolds')
        result = make_empty_result(featureCount, horizonDays, ridgeLambda);
        return;
    end
    rethrow(failure);
end

foldResults = [];
for foldIndex = 1:numel(folds)
    fold = folds(foldIndex);
    [trainMask, validationMask, testMask] = ...
        sxb_train_internal_fold_masks(generation, dayId, fold);
    trainCount = nnz(trainMask);
    validationCount = nnz(validationMask);
    testCount = nnz(testMask);
    if trainCount < 10 || validationCount < 1 || testCount < 1
        error('SectorBourse:Training:InsufficientFold', ...
            '折 %d 样本不足：train=%d validation=%d test=%d', ...
            fold.foldIndex, trainCount, validationCount, testCount);
    end

    % 标准化中心/尺度和回归系数都只来自当前折训练行；验证和测试只做前向变换。
    [scaledFeatures, ~, scale] = ...
        sxb_train_internal_standardize(featureMatrix, trainMask);
    [coefficients, intercept] = sxb_train_internal_ridge_fit( ...
        scaledFeatures(trainMask, :), target(trainMask), ridgeLambda);
    validationIndices = find(validationMask);
    testIndices = find(testMask);
    validationPrediction = ...
        intercept + scaledFeatures(validationMask, :) * coefficients;
    testPrediction = ...
        intercept + scaledFeatures(testMask, :) * coefficients;
    trainMean = mean(target(trainMask));
    testMeanPrediction = repmat(trainMean, testCount, 1);
    rawCoefficients = (coefficients(:) ./ scale(:))';

    current = struct();
    current.fold = fold;
    current.trainCount = trainCount;
    current.validationCount = validationCount;
    current.testCount = testCount;
    current.validationIndices = validationIndices;
    current.testIndices = testIndices;
    current.validationPrediction = validationPrediction;
    current.testPrediction = testPrediction;
    current.testMeanPrediction = testMeanPrediction;
    current.testZeroPrediction = zeros(testCount, 1);
    current.testFoldIndex = repmat(double(fold.foldIndex), testCount, 1);
    current.validationFoldIndex = ...
        repmat(double(fold.foldIndex), validationCount, 1);
    current.standardizedCoefficients = coefficients;
    current.rawCoefficients = rawCoefficients;
    current.intercept = intercept;
    if isempty(foldResults)
        foldResults = current;
    else
        foldResults(end + 1) = current; %#ok<AGROW>
    end
end

validationIndices = vertcat(foldResults.validationIndices);
testIndices = vertcat(foldResults.testIndices);
validationPrediction = vertcat(foldResults.validationPrediction);
testPrediction = vertcat(foldResults.testPrediction);
testMeanPrediction = vertcat(foldResults.testMeanPrediction);
testZeroPrediction = vertcat(foldResults.testZeroPrediction);
rawMatrix = vertcat(foldResults.rawCoefficients);

result = struct();
result.folds = folds;
result.foldResults = foldResults;
result.foldCount = numel(folds);
result.featureCount = featureCount;
result.horizonDays = horizonDays;
result.ridgeLambda = ridgeLambda;
result.trainRows = sum([foldResults.trainCount]);
result.validationRows = numel(validationIndices);
result.testRows = numel(testIndices);
result.validationIndices = validationIndices;
result.validationFoldIndex = ...
    vertcat(foldResults.validationFoldIndex);
result.validationActual = target(validationIndices);
result.validationPrediction = validationPrediction;
result.testIndices = testIndices;
result.testFoldIndex = vertcat(foldResults.testFoldIndex);
result.testActual = target(testIndices);
result.testPrediction = testPrediction;
result.testMeanPrediction = testMeanPrediction;
result.testZeroPrediction = testZeroPrediction;
result.standardizedCoefficients = ...
    vertcat(foldResults.standardizedCoefficients);
if options.includeRawCoefficients
    result.rawCoefficients = mean(rawMatrix, 1);
else
    result.rawCoefficients = [];
end
end

function result = make_empty_result(featureCount, horizonDays, ridgeLambda)
%MAKE_EMPTY_RESULT 构造字段完整的空结果，避免调用方因字段不存在再写一套分支。
foldResults = struct( ...
    'fold', {}, ...
    'trainCount', {}, ...
    'validationCount', {}, ...
    'testCount', {}, ...
    'validationIndices', {}, ...
    'testIndices', {}, ...
    'validationPrediction', {}, ...
    'testPrediction', {}, ...
    'testMeanPrediction', {}, ...
    'testZeroPrediction', {}, ...
    'testFoldIndex', {}, ...
    'validationFoldIndex', {}, ...
    'standardizedCoefficients', {}, ...
    'rawCoefficients', {}, ...
    'intercept', {});
result = struct();
result.folds = [];
result.foldResults = foldResults;
result.foldCount = 0;
result.featureCount = featureCount;
result.horizonDays = horizonDays;
result.ridgeLambda = ridgeLambda;
result.trainRows = 0;
result.validationRows = 0;
result.testRows = 0;
result.validationIndices = zeros(0, 1);
result.validationFoldIndex = zeros(0, 1);
result.validationActual = zeros(0, 1);
result.validationPrediction = zeros(0, 1);
result.testIndices = zeros(0, 1);
result.testFoldIndex = zeros(0, 1);
result.testActual = zeros(0, 1);
result.testPrediction = zeros(0, 1);
result.testMeanPrediction = zeros(0, 1);
result.testZeroPrediction = zeros(0, 1);
result.standardizedCoefficients = zeros(0, featureCount);
result.rawCoefficients = [];
end
