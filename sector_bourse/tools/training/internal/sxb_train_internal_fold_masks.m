function [trainMask, validationMask, testMask] = ...
        sxb_train_internal_fold_masks(generation, dayId, fold)
%TRAINING_FOLD_MASKS 为单个 walk-forward 折构造训练/验证/测试行掩码。
%
% 关键不变量：
%   1. 三个掩码都必须同时匹配 fold.generation 的完整序列 ID；不同 generation
%      即使 dayId 数字相同也绝不混入同一折。
%   2. 区间边界使用真实 dayId 判断，不把缺失日期或行序号当成时间。
%   3. TOP_walk_forward_folds 已负责 purge/embargo 边界；本函数只精确切片，不再次扩张
%      或缩小边界，以保证不同实验入口使用完全相同的样本集合。

generation = string(generation);
generation = generation(:);
dayId = double(dayId(:));
if numel(generation) ~= numel(dayId)
    error('SectorBourse:Training:InvalidInput', ...
        'generation 与 dayId 长度必须一致');
end
requiredFields = ["generation", "trainStart", "trainEnd", ...
    "validationStart", "validationEnd", "testStart", "testEnd"];
for index = 1:numel(requiredFields)
    if ~isfield(fold, char(requiredFields(index)))
        error('SectorBourse:Training:InvalidInput', ...
            'fold 缺少字段 %s', requiredFields(index));
    end
end

generationMask = generation == string(fold.generation);
trainMask = generationMask ...
    & dayId >= double(fold.trainStart) ...
    & dayId <= double(fold.trainEnd);
validationMask = generationMask ...
    & dayId >= double(fold.validationStart) ...
    & dayId <= double(fold.validationEnd);
testMask = generationMask ...
    & dayId >= double(fold.testStart) ...
    & dayId <= double(fold.testEnd);
end
