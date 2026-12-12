package com.hjl.ojcodesandbox.controller;

import com.hjl.ojcodesandbox.model.ExecuteCaseRequest;
import com.hjl.ojcodesandbox.model.ExecuteCodeRequest;
import com.hjl.ojcodesandbox.model.ExecuteCodeResponse;
import com.hjl.ojcodesandbox.model.JudgeInfo;
import com.hjl.ojcodesandbox.model.QuestionSubmitLanguageEnum;
import com.hjl.ojcodesandbox.sandbox.cache.CaseInputCache;
import com.hjl.ojcodesandbox.sandbox.dispatch.DockerCodeSandboxDispatcher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(MainController.class)
@ActiveProfiles("dev")
// 鉴权由 SandboxAuthFilter 负责（见 SandboxAuthFilterTest），本测试聚焦 Controller 行为
@TestPropertySource(properties = "codesandbox.auth.enabled=false")
class MainControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private DockerCodeSandboxDispatcher dockerCodeSandboxDispatcher;

    @MockBean
    private CaseInputCache caseInputCache;

    private static final String HASH = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    @Test
    void v2AnswersWithTheMissingInputsAndDoesNotRunAnything() throws Exception {
        when(caseInputCache.resolve(any())).thenReturn(Collections.singletonList(HASH));

        mockMvc.perform(post("/v2/executeCode")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cases\":[{\"inputHash\":\"" + HASH + "\"}],\"code\":\"source\",\"language\":\"java\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.missing[0]").value(HASH));

        verify(dockerCodeSandboxDispatcher, never()).executeCode(any());
    }

    @Test
    void v2RunsOnceEveryInputIsCached() throws Exception {
        when(caseInputCache.resolve(any())).thenReturn(Collections.emptyList());
        when(dockerCodeSandboxDispatcher.executeCode(any())).thenReturn(ExecuteCodeResponse.builder()
                .outputList(Collections.singletonList("3")).status(1).judgeInfo(new JudgeInfo()).build());

        mockMvc.perform(post("/v2/executeCode")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cases\":[{\"inputHash\":\"" + HASH + "\"}],\"code\":\"source\",\"language\":\"java\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outputList[0]").value("3"));

        ArgumentCaptor<List<ExecuteCaseRequest>> cases = listCaptor();
        verify(caseInputCache).resolve(cases.capture());
        assertEquals(HASH, cases.getValue().get(0).getInputHash());
    }

    @Test
    void v2RefusesAnInputThatDoesNotMatchItsHash() throws Exception {
        when(caseInputCache.resolve(any())).thenThrow(new IllegalArgumentException("inputHash does not match the input"));

        mockMvc.perform(post("/v2/executeCode")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cases\":[{\"input\":\"1\",\"inputHash\":\"" + HASH + "\"}],\"code\":\"source\",\"language\":\"java\"}"))
                .andExpect(status().isBadRequest());

        verify(dockerCodeSandboxDispatcher, never()).executeCode(any());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ArgumentCaptor<List<ExecuteCaseRequest>> listCaptor() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(List.class);
    }

    @ParameterizedTest
    @EnumSource(QuestionSubmitLanguageEnum.class)
    void acceptsEverySupportedLanguageThroughUnifiedRoute(QuestionSubmitLanguageEnum language) throws Exception {
        ExecuteCodeResponse response = ExecuteCodeResponse.builder()
                .outputList(Arrays.asList("3", "7"))
                .message("Execution completed")
                .status(1)
                .judgeInfo(new JudgeInfo())
                .build();
        when(dockerCodeSandboxDispatcher.executeCode(any())).thenReturn(response);

        mockMvc.perform(post("/executeCode")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cases\":["
                                + "{\"args\":[\"hello world\",\"\"]},"
                                + "{\"args\":[\"[1,2,3]\",\"4\"]},"
                                + "{\"args\":[\"[[1,2],[3,4]]\"]},"
                                + "{\"args\":[\"& calc\",\"$(command)\"]}],"
                                + "\"code\":\"source\",\"language\":\"" + language.getValue() + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(1))
                .andExpect(jsonPath("$.outputList[0]").value("3"))
                .andExpect(jsonPath("$.outputList[1]").value("7"));

        ArgumentCaptor<ExecuteCodeRequest> requestCaptor = ArgumentCaptor.forClass(ExecuteCodeRequest.class);
        verify(dockerCodeSandboxDispatcher).executeCode(requestCaptor.capture());
        ExecuteCodeRequest request = requestCaptor.getValue();
        assertEquals(4, request.getCases().size());
        assertEquals(Arrays.asList("hello world", ""), request.getCases().get(0).getArgs());
        assertEquals(Arrays.asList("[1,2,3]", "4"), request.getCases().get(1).getArgs());
        assertEquals(Arrays.asList("[[1,2],[3,4]]"), request.getCases().get(2).getArgs());
        assertEquals(Arrays.asList("& calc", "$(command)"), request.getCases().get(3).getArgs());
    }
}
