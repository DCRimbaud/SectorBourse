function names = sxb_train_internal_existing_columns(tableData, candidates)
%TRAINING_EXISTING_COLUMNS 按候选顺序返回 CSV 中实际存在的白名单特征列。
%
% 设计原因：
%   不同版本导出的 CSV 可能尚无新特征；调用方传入“当前支持的白名单”，本函数只保留
%   真实存在的列并保持白名单顺序。绝不在表里自行寻找未知列，避免 Mod 扩展字段、
%   标识符或标签列意外进入训练。重复候选去重且保留首次出现位置。
%
% 失败语义：
%   一个白名单列都不存在时抛出 NoSupportedFeatureColumns，让上层明确失败而不是构造
%   0 列矩阵后继续产生无意义模型。

if ~istable(tableData)
    error('SectorBourse:Training:InvalidInput', ...
        'tableData 必须是 MATLAB table');
end
available = string(tableData.Properties.VariableNames);
candidates = string(candidates);
candidates = candidates(:)';
names = strings(1, 0);
seen = strings(1, 0);
for index = 1:numel(candidates)
    candidate = candidates(index);
    if strlength(candidate) == 0 || any(seen == candidate)
        continue;
    end
    seen(end + 1) = candidate; %#ok<AGROW>
    if ismember(candidate, available)
        names(end + 1) = candidate; %#ok<AGROW>
    end
end
if isempty(names)
    error('SectorBourse:Training:NoSupportedFeatureColumns', ...
        'CSV 中没有任何受支持的特征列');
end
end
