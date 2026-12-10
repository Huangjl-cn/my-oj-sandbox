package com.hjl.ojcodesandbox.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExecuteCodeRequest {

    private String code;

    private String language;

    private List<ExecuteCaseRequest> cases;

    /**
     * 每个用例的 CPU 时间上限（毫秒，已含语言补偿）；不传时用沙箱默认值
     */
    private Long timeLimit;

    /**
     * 运行容器的内存上限（KB，已含语言补偿）；不传时用沙箱默认值
     */
    private Long memoryLimit;
}
