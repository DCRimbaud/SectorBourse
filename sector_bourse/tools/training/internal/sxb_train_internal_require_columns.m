function sxb_train_internal_require_columns(tableData, required)
%TRAINING_REQUIRE_COLUMNS 校验表格存在调用方声明必需的列。
%
% 输入：
%   tableData  readtable 读取的训练表
%   required   char、string、cellstr 或 string 数组形式的必需列名
%
% 失败语义：
%   表类型不符、列名为空或任一必需列缺失时立即抛出带稳定 identifier 的错误；
%   不尝试大小写猜测、不把缺失列自动补零，保证后续数据流只处理真实存在的字段。

if ~istable(tableData)
    error('SectorBourse:Training:InvalidInput', ...
        'tableData 必须是 MATLAB table');
end
required = string(required);
required = required(:)';
available = string(tableData.Properties.VariableNames);
for index = 1:numel(required)
    name = required(index);
    if strlength(name) == 0
        error('SectorBourse:Training:InvalidInput', ...
            '必需列名不能为空');
    end
    if ~ismember(name, available)
        error('SectorBourse:Training:MissingColumn', ...
            'CSV 缺少必需列 %s', name);
    end
end
end
