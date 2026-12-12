package com.hjl.ojcodesandbox.controller;

import com.hjl.ojcodesandbox.model.ExecuteCodeRequest;
import com.hjl.ojcodesandbox.sandbox.cache.CaseInputCache;
import com.hjl.ojcodesandbox.sandbox.dispatch.DockerCodeSandboxDispatcher;
import com.hjl.ojcodesandbox.sandbox.result.SandboxResponseFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;
import java.io.IOException;
import java.util.Collections;
import java.util.List;

@RestController
@RequestMapping("/")
public class MainController {

    @Resource
    private DockerCodeSandboxDispatcher dockerCodeSandboxDispatcher;

    @Resource
    private CaseInputCache caseInputCache;

    @GetMapping("/health")
    public String healthCheck() {
        return "ok";
    }

    /**
     * 执行代码（docker沙箱）。鉴权由 SandboxAuthFilter 统一处理。
     *
     * @param executeCodeRequest 代码执行请求
     * @return 代码执行响应
     */
    @PostMapping("/executeCode")
    public ResponseEntity<?> executeCode(@RequestBody ExecuteCodeRequest executeCodeRequest) {
        return ResponseEntity.ok(dockerCodeSandboxDispatcher.executeCode(executeCodeRequest));
    }

    /**
     * 执行代码（v2）：用例可以只带标准输入的指纹 inputHash，用缓存里的输入（见 CaseInputCache）。
     * 缓存里缺的不执行，回 409 和缺的指纹 {"missing": [...]}，调用方带上这些的原文（和指纹）再发；带了原文的顺便存进缓存。
     * 指纹格式不对、原文和指纹对不上回 400。
     */
    @PostMapping("/v2/executeCode")
    public ResponseEntity<?> executeCodeV2(@RequestBody ExecuteCodeRequest executeCodeRequest) throws IOException {
        List<String> missing;
        try {
            missing = caseInputCache.resolve(executeCodeRequest.getCases());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(SandboxResponseFactory.systemError(e.getMessage()));
        }
        if (!missing.isEmpty()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Collections.singletonMap("missing", missing));
        }
        return ResponseEntity.ok(dockerCodeSandboxDispatcher.executeCode(executeCodeRequest));
    }

}
