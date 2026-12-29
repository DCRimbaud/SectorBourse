function [coefficients, intercept] = sxb_train_internal_ridge_fit(matrix, target, ridgeLambda)
%TRAINING_RIDGE_FIT 在标准化特征矩阵上拟合带截距的岭回归。
%
% matrix       已标准化特征矩阵（不要在这里再次改变尺度）
% target       训练目标列向量，例如未来收益 PPM
% ridgeLambda  正则系数；>=0，越大系数越收缩
%
% 数学形式：min ||y - (b + Xw)||^2 + lambda * ||w||^2
% 实现使用增广矩阵最小二乘，而不是显式解正规方程；在特征尺度差异或病态设计下
% 数值更稳，同时保持截距 b 不参与惩罚。
ridgeLambda = sxb_train_internal_validate_ridge_lambda(ridgeLambda);
if ~isnumeric(matrix) || isempty(matrix) || ndims(matrix) ~= 2 ...
        || ~isreal(matrix) || any(~isfinite(matrix), 'all')
    error('SectorBourse:Training:InvalidInput', ...
        'matrix 必须是非空、有限、实数二维矩阵');
end
if ~isnumeric(target) || numel(target) ~= size(matrix, 1) ...
        || ~isreal(target) || any(~isfinite(target(:)))
    error('SectorBourse:Training:InvalidInput', ...
        'target 必须是长度匹配的有限实数向量');
end
target = double(target(:));
sampleCount = size(matrix, 1);
featureCount = size(matrix, 2);
design = [ones(sampleCount, 1), matrix];
if ridgeLambda == 0
    beta = design \ target;
else
    % 每行对应一个被惩罚系数，第 1 列是截距（固定为 0），其余是特征系数。
    penalty = sqrt(ridgeLambda) * [zeros(featureCount, 1), eye(featureCount)];
    rhs = [target; zeros(featureCount, 1)];
    beta = [design; penalty] \ rhs;
end
intercept = beta(1);
coefficients = beta(2:end);
end
