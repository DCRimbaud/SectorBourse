function [matrix, finiteRows] = sxb_train_internal_feature_matrix(tableData, featureNames)
%TRAINING_FEATURE_MATRIX 把白名单特征列转换为数值矩阵并返回逐行完整性。
%
% 输入：
%   tableData     readtable 读取的 table
%   featureNames  已确认存在的特征列名（string/char/cellstr）
%
% 输出：
%   matrix       N x F double 矩阵；无法解析的单元格保留为 NaN，绝不静默补 0
%   finiteRows   N x 1 logical；仅当该行全部特征有限时为 true
%
% 统一使用 sxb_train_internal_numeric_column 处理 MATLAB 因空值推断成不同列类型的 CSV，
% 让所有实验入口得到一致的“特征缺失即无效样本”语义。

if ~istable(tableData)
    error('SectorBourse:Training:InvalidInput', ...
        'tableData 必须是 MATLAB table');
end
featureNames = string(featureNames);
featureNames = featureNames(:)';
rowCount = height(tableData);
if isempty(featureNames)
    matrix = zeros(rowCount, 0);
    finiteRows = true(rowCount, 1);
    return;
end
matrix = zeros(rowCount, numel(featureNames));
for index = 1:numel(featureNames)
    matrix(:, index) = sxb_train_internal_numeric_column(tableData, featureNames(index));
end
finiteRows = all(isfinite(matrix), 2);
end
