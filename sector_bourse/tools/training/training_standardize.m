function [scaled, center, scale] = training_standardize(matrix, trainingMask)
%TRAINING_STANDARDIZE 只用训练行计算均值和标准差，再标准化整个矩阵。
%
% matrix        原始特征矩阵（每行一个样本、每列一个特征）
% trainingMask  当前折训练行的逻辑索引
%
% 返回：
%   scaled  标准化后的矩阵
%   center  训练集每列均值
%   scale   训练集每列标准差；常数列用 1 代替，避免除零
%
% 防泄漏关键：验证集和测试集绝不能参与 center/scale 的计算。
if ~any(trainingMask)
    error('SectorBourse:Training:EmptyTrainingMask', ...
        'trainingMask 至少要包含一个训练样本');
end
center = mean(matrix(trainingMask, :), 1);
scale = std(matrix(trainingMask, :), 0, 1);
scale(~isfinite(scale) | scale == 0) = 1;
scaled = (matrix - center) ./ scale;
end
