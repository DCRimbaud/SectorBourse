function [folds, config] = TOP_walk_forward_folds(generation, dayId, horizonDays, varargin)
%TOP_WALK_FORWARD_FOLDS 生成严格不泄漏的滚动时间切分。
%
% 输入：
%   generation   每个样本所属的数据序列标识（字符串或字符串数组）
%   dayId        每个样本对应的已观察游戏日 ID；允许记录中断造成的缺口
%   horizonDays  预测未来多少天；训练标签会看到 trainEnd 之后的 horizonDays 天，
%                所以必须留出至少同样长的隔离带，防止训练标签碰到验证/测试日期
%
% 可选参数（名称/值对）：
%   'InitialTrainDays' 首折最少训练天数，默认 60
%   'ValidationDays'   每折验证集天数，默认 15
%   'TestDays'         每折测试集天数，默认 15
%   'StepDays'         每隔多少天滚动一次，默认等于 TestDays
%   'PurgeDays'        隔离天数，默认等于 horizonDays，且不能小于 horizonDays
%   'EmbargoDays'      额外禁运天数，默认 1
%   'MaxTrainDays'     每折最多保留最近多少天训练样本；默认 Inf 表示历史不断累积
%
% 时间轴结构：
%   [ trainStart .. trainEnd ] [ purge + embargo ] [ validation ] [ purge + embargo ] [ test ]
%
% 输出：
%   folds   每折一个 struct，包含 train/validation/test 的起止 dayId 和哈希摘要
%   config  最终生效的切分参数与折数
%
% 关键不变量：
%   1. 同一 generation 按实际观察到的 dayId 排序切折，不补造缺失日期；缺口处的标签与
%      滞后特征已由导出器截断，真实 dayId 的隔离检查在跨缺口时只会更严格；
%   2. trainEnd 的未来标签不能进入 validationStart；
%   3. validationEnd 的未来标签不能进入 testStart；
%   4. 标准化和拟合只能在当前折的 trainMask 内完成，绝不能触碰验证/测试样本。

add_internal_path();
if nargin < 3
    error('SectorBourse:Training:InvalidInput', ...
        'generation, dayId and horizonDays are required');
end
generation = string(generation);
generation = generation(:);
if ~isnumeric(dayId) || ~isreal(dayId)
    error('SectorBourse:Training:InvalidInput', ...
        'dayId must be a real numeric vector');
end
dayId = double(dayId(:));
if numel(generation) ~= numel(dayId)
    error('SectorBourse:Training:InvalidInput', ...
        'generation and dayId must have equal length');
end
if isempty(generation)
    error('SectorBourse:Training:InvalidInput', ...
        'generation and dayId must not be empty');
end
if any(ismissing(generation)) || any(strlength(generation) == 0)
    error('SectorBourse:Training:InvalidInput', ...
        'generation must not contain missing or empty identifiers');
end
horizonDays = sxb_train_internal_validate_horizon(horizonDays);

options = struct( ...
    'initialtraindays', 60, ...
    'validationdays', 15, ...
    'testdays', 15, ...
    'stepdays', NaN, ...
    'purgedays', horizonDays, ...
    'embargodays', 1, ...
    'maxtraindays', Inf);
if mod(numel(varargin), 2) ~= 0
    error('SectorBourse:Training:InvalidInput', ...
        'walk-forward options must be name/value pairs');
end
for index = 1:2:numel(varargin)
    % 统一转小写匹配参数名，方便大小写不同的调用方传入同名选项。
    name = lower(char(string(varargin{index})));
    value = varargin{index + 1};
    if ~isfield(options, name)
        error('SectorBourse:Training:InvalidInput', ...
            'unknown walk-forward option: %s', char(string(varargin{index})));
    end
    options.(name) = value;
end

initialTrainDays = requirePositiveInteger(options.initialtraindays, 'InitialTrainDays');
validationDays = requirePositiveInteger(options.validationdays, 'ValidationDays');
testDays = requirePositiveInteger(options.testdays, 'TestDays');
if isnumeric(options.stepdays) && isscalar(options.stepdays) ...
        && isnan(options.stepdays)
    stepDays = testDays;
else
    stepDays = requirePositiveInteger(options.stepdays, 'StepDays');
end
purgeDays = requirePositiveInteger(options.purgedays, 'PurgeDays');
if purgeDays < horizonDays
    error('SectorBourse:Training:InvalidInput', ...
        'PurgeDays must be at least horizonDays');
end
embargoDays = requireNonNegativeInteger(options.embargodays, 'EmbargoDays');
% MaxTrainDays 是训练窗口上限：为空表示扩张窗口，有限正整数表示只取最近 N 天。
maxTrainDays = options.maxtraindays;
if isnumeric(maxTrainDays) && isscalar(maxTrainDays) ...
        && isinf(maxTrainDays) && maxTrainDays > 0
    % 默认保持扩张训练窗口；显式传入有限值时只保留最近 N 天训练样本。
    maxTrainDays = [];
else
    maxTrainDays = requirePositiveInteger(maxTrainDays, 'MaxTrainDays');
    if maxTrainDays < initialTrainDays
        error('SectorBourse:Training:InvalidInput', ...
            'MaxTrainDays must be at least InitialTrainDays');
    end
end

gap = purgeDays + embargoDays;
generations = unique(generation);
foldCells = {};
for generationIndex = 1:numel(generations)
    % 不同 generation 分别切折，不能把不同存档/来源的日期混成一条时间轴。
    currentGeneration = generations(generationIndex);
    rows = find(generation == currentGeneration);
    % 先取唯一日期检查连续性；同一游戏日可以有多只股票，行数会大于天数。
    days = unique(dayId(rows));
    if isempty(days)
        continue;
    end
    if any(~isfinite(days)) || any(days < 0) || any(days ~= floor(days))
        error('SectorBourse:Training:InvalidInput', ...
            'dayId must contain non-negative integers');
    end
    % 录制可能因关闭采集或未保存而出现缺口；这里保留实际观察日序列，不补零也不伪造日期。
    % validateFold 仍按真实 dayId 检查 purge 与 embargo，段内步长 1、跨段间隔更大。

    testStartIndex = initialTrainDays + gap + validationDays + gap;
    foldIndex = 0;
    while testStartIndex + testDays <= numel(days)
        % 已知测试起点，反推验证段和训练段；两处 gap 都包含 purge+embargo。
        validationStartIndex = testStartIndex - gap - validationDays;
        validationEndIndex = testStartIndex - gap - 1;
        trainEndIndex = validationStartIndex - gap - 1;
        testEndIndex = testStartIndex + testDays - 1;
        if trainEndIndex < initialTrainDays - 1
            error('SectorBourse:Training:InvalidInput', ...
                'internal walk-forward boundary underflow');
        end
        if isempty(maxTrainDays)
            % 默认：训练集从第 1 天开始，随折数扩张。
            trainStartIndex = 1;
        else
            % 长期数据：只保留 trainEnd 之前最近 MaxTrainDays 天，形成滚动窗口。
            trainStartIndex = max(1, trainEndIndex - maxTrainDays + 1);
        end
        current = struct( ...
            'foldIndex', foldIndex, ...
            'generation', currentGeneration, ...
            'trainStart', days(trainStartIndex), ...
            'trainEnd', days(trainEndIndex), ...
            'validationStart', days(validationStartIndex), ...
            'validationEnd', days(validationEndIndex), ...
            'testStart', days(testStartIndex), ...
            'testEnd', days(testEndIndex), ...
            'horizonDays', horizonDays, ...
            'purgeDays', purgeDays, ...
            'embargoDays', embargoDays, ...
            'maxTrainDays', maxTrainDays);
        validateFold(current);
        foldCells{end + 1} = current; %#ok<AGROW>
        foldIndex = foldIndex + 1;
        testStartIndex = testStartIndex + stepDays;
    end
end

if isempty(foldCells)
    minimum = initialTrainDays + 2 * gap + validationDays + testDays;
    error('SectorBourse:Training:NoFolds', ...
        ['No complete walk-forward folds fit: need at least %d observed ', ...
         'daily points for horizon=%d purge=%d embargo=%d'], ...
        minimum, horizonDays, purgeDays, embargoDays);
end

folds = vertcat(foldCells{:});
% 按 foldIndex 排序，保证输出顺序稳定，便于对比不同实验的参数文件。
keys = [[folds.foldIndex]', (1:numel(folds))'];
orderMatrix = sortrows(keys, [1 2]);
order = orderMatrix(:, 2);
folds = folds(order);
config = struct( ...
    'horizonDays', horizonDays, ...
    'initialTrainDays', initialTrainDays, ...
    'validationDays', validationDays, ...
    'testDays', testDays, ...
    'stepDays', stepDays, ...
    'purgeDays', purgeDays, ...
    'embargoDays', embargoDays, ...
    'maxTrainDays', maxTrainDays, ...
    'foldCount', numel(folds));
end

function validateFold(fold)
% 双重检查标签隔离：训练标签的最远未来日仍在验证段开始之前，验证段同理。
if fold.trainEnd + fold.horizonDays + fold.embargoDays >= fold.validationStart
    error('SectorBourse:Training:InvalidInput', ...
        'train labels enter validation after embargo');
end
if fold.validationEnd + fold.horizonDays + fold.embargoDays >= fold.testStart
    error('SectorBourse:Training:InvalidInput', ...
        'validation labels enter test after embargo');
end
end

function value = requirePositiveInteger(input, label)
value = requireInteger(input, label);
if value <= 0
    error('SectorBourse:Training:InvalidInput', '%s must be positive', label);
end
end

function value = requireNonNegativeInteger(input, label)
value = requireInteger(input, label);
if value < 0
    error('SectorBourse:Training:InvalidInput', ...
        '%s must be non-negative', label);
end
end

function value = requireInteger(input, label)
if ~isnumeric(input) || ~isscalar(input) || ~isfinite(input) || ...
        input ~= floor(input)
    error('SectorBourse:Training:InvalidInput', ...
        '%s must be a finite integer scalar', label);
end
value = double(input);
end

function add_internal_path()
%ADD_INTERNAL_PATH 顶层入口自动暴露 internal/ 共享实现。
root = fileparts(mfilename('fullpath'));
internalDir = fullfile(root, 'internal');
if exist(internalDir, 'dir')
    addpath(internalDir);
end
end
