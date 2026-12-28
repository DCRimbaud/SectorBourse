function value = training_numeric_column(tableData, name)
%TRAINING_NUMERIC_COLUMN 安全地把表格中的一列转换为 double 列向量。
%
% CSV 被 readtable 读取后，同一列可能因为空值或格式被识别成 numeric、string
% 或 cell；本函数统一转成 double，并把不可解析内容保留为 NaN 供调用方过滤。
column = tableData.(char(string(name)));
if isnumeric(column)
    value = double(column);
else
    value = str2double(string(column));
end
value = value(:);
end
