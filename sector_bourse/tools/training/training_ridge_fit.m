function [coefficients, intercept] = training_ridge_fit(matrix, target, ridgeLambda)
%TRAINING_RIDGE_FIT 在标准化特征矩阵上拟合带截距的岭回归。
%
% matrix       已标准化特征矩阵（不要在这里再次改变尺度）
% target       训练目标列向量，例如未来收益 PPM
% ridgeLambda  正则系数；>=0，越大系数越收缩
%
% 数学形式：min ||y - (b + Xw)||^2 + lambda * ||w||^2
% 截距 b 不参与惩罚，因此惩罚矩阵左上角置 0。
if ~isscalar(ridgeLambda) || ~isfinite(ridgeLambda) || ridgeLambda < 0
    error('SectorBourse:Training:InvalidLambda', ...
        'ridgeLambda 必须是有限非负数');
end
design = [ones(size(matrix, 1), 1), matrix];
penalty = ridgeLambda * eye(size(design, 2));
penalty(1, 1) = 0;
beta = (design' * design + penalty) \ (design' * target(:));
intercept = beta(1);
coefficients = beta(2:end);
end
