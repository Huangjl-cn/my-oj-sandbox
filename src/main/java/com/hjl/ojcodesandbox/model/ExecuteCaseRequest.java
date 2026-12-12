package com.hjl.ojcodesandbox.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.nio.file.Path;
import java.util.List;

/**
 * 一次程序运行：input 原样作为标准输入；args 是追加在运行命令后面的参数（旧接口，后端已不再使用）。
 * v2 接口（/v2/executeCode）里可以只带标准输入的指纹 inputHash、不带 input，由缓存里的文件当标准输入（见 CaseInputCache）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExecuteCaseRequest {

    /**
     * 标准输入的完整内容，不传等同于空输入
     */
    private String input;

    private List<String> args;

    /**
     * 标准输入的 SHA-256（小写十六进制），只在 v2 接口里用
     */
    private String inputHash;

    /**
     * v2 接口在缓存里找到的输入文件：有它时直接复制成用例的输入，不读进内存。不从请求里读
     */
    @JsonIgnore
    @ToString.Exclude
    private transient Path inputFile;
}
