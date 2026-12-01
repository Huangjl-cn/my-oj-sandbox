package com.hjl.ojcodesandbox.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 一次程序运行：input 原样作为标准输入；args 是追加在运行命令后面的参数（旧接口，后端已不再使用）。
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
}
