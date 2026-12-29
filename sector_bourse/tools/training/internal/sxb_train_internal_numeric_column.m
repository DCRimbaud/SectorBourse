function value = sxb_train_internal_numeric_column(tableData, name)
%TRAINING_NUMERIC_COLUMN 安全地把表格中的一列转换为 double 列向量。
%
% CSV 被 readtable 读取后，同一列可能因为空值或混合格式被识别为 numeric、string、
% cell 或 categorical；本函数统一转成 double 列向量，并把不可解析内容保留为 NaN，
% 由调用方显式过滤。这里不补零、不猜测缺失值，也不接受复数。
if ~istable(tableData)
    error('SectorBourse:Training:InvalidInput', ...
        'tableData 必须是 MATLAB table');
end
columnName = char(string(name));
if strlength(string(columnName)) == 0 ...
        || ~ismember(string(columnName), string(tableData.Properties.VariableNames))
    error('SectorBourse:Training:MissingColumn', ...
        'CSV 缺少列 %s', columnName);
end
column = tableData.(columnName);
if isnumeric(column)
    value = double(column);
else
    value = str2double(string(column));
end
if ~isreal(value)
    error('SectorBourse:Training:InvalidInput', ...
        '列 %s 不能包含复数', columnName);
end
value = value(:);
end
