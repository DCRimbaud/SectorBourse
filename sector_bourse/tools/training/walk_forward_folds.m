function [folds, config] = walk_forward_folds(generation, dayId, horizonDays, varargin)
%WALK_FORWARD_FOLDS Build leak-free expanding train / rolling validation-test folds.
% Every fold reserves max(horizon, purge) plus embargo between train and validation,
% and again between validation and test. Day IDs must be consecutive per generation.

if nargin < 3
    error('SectorBourse:Training:InvalidInput', ...
        'generation, dayId and horizonDays are required');
end
generation = string(generation);
generation = generation(:);
dayId = double(dayId(:));
if numel(generation) ~= numel(dayId)
    error('SectorBourse:Training:InvalidInput', ...
        'generation and dayId must have equal length');
end
horizonDays = requirePositiveInteger(horizonDays, 'horizonDays');
if horizonDays > 365
    error('SectorBourse:Training:InvalidInput', ...
        'horizonDays must be within 1..365');
end

options = struct( ...
    'initialtraindays', 60, ...
    'validationdays', 15, ...
    'testdays', 15, ...
    'stepdays', NaN, ...
    'purgedays', horizonDays, ...
    'embargodays', 1);
if mod(numel(varargin), 2) ~= 0
    error('SectorBourse:Training:InvalidInput', ...
        'walk-forward options must be name/value pairs');
end
for index = 1:2:numel(varargin)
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
if isnan(options.stepdays)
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

gap = purgeDays + embargoDays;
generations = unique(generation);
foldCells = {};
for generationIndex = 1:numel(generations)
    currentGeneration = generations(generationIndex);
    rows = find(generation == currentGeneration);
    days = unique(dayId(rows));
    if isempty(days)
        continue;
    end
    if any(~isfinite(days)) || any(days < 0) || any(days ~= floor(days))
        error('SectorBourse:Training:InvalidInput', ...
            'dayId must contain non-negative integers');
    end
    if numel(days) > 1 && any(diff(days) ~= 1)
        error('SectorBourse:Training:InvalidInput', ...
            'dayIds must be consecutive within each generation');
    end

    testStartIndex = initialTrainDays + gap + validationDays + gap;
    foldIndex = 0;
    while testStartIndex + testDays <= numel(days)
        validationStartIndex = testStartIndex - gap - validationDays;
        validationEndIndex = testStartIndex - gap - 1;
        trainEndIndex = validationStartIndex - gap - 1;
        testEndIndex = testStartIndex + testDays - 1;
        if trainEndIndex < initialTrainDays - 1
            error('SectorBourse:Training:InvalidInput', ...
                'internal walk-forward boundary underflow');
        end
        current = struct( ...
            'foldIndex', foldIndex, ...
            'generation', currentGeneration, ...
            'trainStart', days(1), ...
            'trainEnd', days(trainEndIndex), ...
            'validationStart', days(validationStartIndex), ...
            'validationEnd', days(validationEndIndex), ...
            'testStart', days(testStartIndex), ...
            'testEnd', days(testEndIndex), ...
            'horizonDays', horizonDays, ...
            'purgeDays', purgeDays, ...
            'embargoDays', embargoDays);
        validateFold(current);
        foldCells{end + 1} = current; %#ok<AGROW>
        foldIndex = foldIndex + 1;
        testStartIndex = testStartIndex + stepDays;
    end
end

if isempty(foldCells)
    minimum = initialTrainDays + 2 * gap + validationDays + testDays;
    error('SectorBourse:Training:NoFolds', ...
        ['No complete walk-forward folds fit: need at least %d consecutive ', ...
         'daily points for horizon=%d purge=%d embargo=%d'], ...
        minimum, horizonDays, purgeDays, embargoDays);
end

folds = vertcat(foldCells{:});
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
    'foldCount', numel(folds));
end

function validateFold(fold)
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
