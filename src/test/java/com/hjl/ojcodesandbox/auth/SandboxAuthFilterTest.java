package com.hjl.ojcodesandbox.auth;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

/**
 * SandboxAuthFilter 验签逻辑测试。
 *
 * <p>使用开发专用密钥对：私钥与 my-oj-backend application-dev.yml 相同，公钥与本仓库 application-dev.yml 相同。
 * 用固定密钥对而不是临时生成，是为了同时验证两个仓库的开发配置确实配对；该私钥已公开，生产不信任。
 * 签名构造逻辑与后端 SandboxAuthSigner 的规范化字符串协议严格一致。
 */
class SandboxAuthFilterTest {

    private static final String KEY_ID = "sandbox-key-dev-2026";

    /**
     * 开发专用私钥（已公开，与后端 application-dev.yml 相同）。
     */
    private static final String TEST_PRIVATE_KEY_BASE64 =
            "MEECAQAwEwYHKoZIzj0CAQYIKoZIzj0DAQcEJzAlAgEBBCA3g4tm7fJYlnSAbBjD7pU8exOMaXToOSfNkCuMzfmfDQ==";

    private static final String TEST_PUBLIC_KEY_BASE64 =
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEujoSoLNpNzIcqf6diJhgPPccfqroPqBFTwxm51jt9cb+JmO8/LLsTgUqRkcLA7Xf3SEpl3TUrzYNdv7K0Nv07w==";

    private static final long CLOCK_SKEW_SECONDS = 300L;

    private static final String REQUEST_BODY =
            "{\"language\":\"go\",\"code\":\"package main\\nfunc main(){}\",\"cases\":[{\"args\":[]}]}";

    private SandboxAuthFilter filter;

    @BeforeEach
    void setUp() throws Exception {
        filter = new SandboxAuthFilter();
        ReflectionTestUtils.setField(filter, "enabled", true);
        ReflectionTestUtils.setField(filter, "keyId", KEY_ID);
        ReflectionTestUtils.setField(filter, "publicKeyConfig", TEST_PUBLIC_KEY_BASE64);
        ReflectionTestUtils.setField(filter, "clockSkewSeconds", CLOCK_SKEW_SECONDS);
        filter.afterPropertiesSet();
    }

    @Test
    void testHealthEndpointBypassesAuth() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/health");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        assertNotNull(chain.getRequest());
    }

    @Test
    void testDisabledAllowsRequestsWithoutHeaders() throws Exception {
        ReflectionTestUtils.setField(filter, "enabled", false);

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/executeCode");
        request.setContent(REQUEST_BODY.getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        assertNotNull(chain.getRequest());
    }

    @Test
    void testValidSignedRequestPasses() throws Exception {
        long timestamp = System.currentTimeMillis();
        String nonce = "nonce-valid-" + System.nanoTime();
        MockHttpServletRequest request = buildSignedRequest(REQUEST_BODY, timestamp, nonce);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        // 下游应收到请求体缓存 wrapper，可再次读取 body
        assertNotNull(chain.getRequest());
        String forwardedBody = chain.getRequest().getReader().lines()
                .reduce("", (a, b) -> a + b);
        assertEquals(REQUEST_BODY, forwardedBody);
    }

    @Test
    void testMissingHeaderRejected() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/executeCode");
        request.setContent(REQUEST_BODY.getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();

        invokeFilter(request, response);

        assertEquals(401, response.getStatus());
    }

    @Test
    void testUnknownKeyIdRejected() throws Exception {
        MockHttpServletRequest request = buildSignedRequest(REQUEST_BODY,
                System.currentTimeMillis(), "nonce-" + System.nanoTime());
        request.removeHeader("X-Sandbox-Key-Id");
        request.addHeader("X-Sandbox-Key-Id", "sandbox-key-attacker");

        MockHttpServletResponse response = new MockHttpServletResponse();
        invokeFilter(request, response);

        assertEquals(401, response.getStatus());
    }

    @Test
    void testInvalidTimestampRejected() throws Exception {
        MockHttpServletRequest request = buildSignedRequest(REQUEST_BODY,
                System.currentTimeMillis(), "nonce-" + System.nanoTime());
        request.removeHeader("X-Sandbox-Timestamp");
        request.addHeader("X-Sandbox-Timestamp", "not-a-number");

        MockHttpServletResponse response = new MockHttpServletResponse();
        invokeFilter(request, response);

        assertEquals(401, response.getStatus());
    }

    @Test
    void testExpiredTimestampRejected() throws Exception {
        long expired = System.currentTimeMillis() - (CLOCK_SKEW_SECONDS + 60) * 1000L;
        MockHttpServletRequest request = buildSignedRequest(REQUEST_BODY, expired,
                "nonce-" + System.nanoTime());

        MockHttpServletResponse response = new MockHttpServletResponse();
        invokeFilter(request, response);

        assertEquals(401, response.getStatus());
    }

    @Test
    void testReplayedNonceRejected() throws Exception {
        long timestamp = System.currentTimeMillis();
        String nonce = "nonce-replay";
        MockHttpServletRequest first = buildSignedRequest(REQUEST_BODY, timestamp, nonce);
        MockHttpServletResponse firstResponse = new MockHttpServletResponse();
        invokeFilter(first, firstResponse);
        assertEquals(200, firstResponse.getStatus());

        MockHttpServletRequest replay = buildSignedRequest(REQUEST_BODY, timestamp, nonce);
        MockHttpServletResponse replayResponse = new MockHttpServletResponse();
        invokeFilter(replay, replayResponse);

        assertEquals(401, replayResponse.getStatus());
        assertTrue(replayResponse.getContentAsString().contains("replayed request"));
    }

    @Test
    void testTamperedBodyRejected() throws Exception {
        MockHttpServletRequest request = buildSignedRequest(REQUEST_BODY,
                System.currentTimeMillis(), "nonce-" + System.nanoTime());
        // 签名基于原始 body 生成，篡改请求体后验签应失败
        request.setContent("{\"language\":\"go\",\"code\":\"hacked\"}".getBytes(StandardCharsets.UTF_8));

        MockHttpServletResponse response = new MockHttpServletResponse();
        invokeFilter(request, response);

        assertEquals(401, response.getStatus());
    }

    @Test
    void testInvalidSignatureRejected() throws Exception {
        MockHttpServletRequest request = buildSignedRequest(REQUEST_BODY,
                System.currentTimeMillis(), "nonce-" + System.nanoTime());
        request.removeHeader("X-Sandbox-Signature");
        request.addHeader("X-Sandbox-Signature", Base64.getEncoder()
                .encodeToString("tampered-signature".getBytes(StandardCharsets.UTF_8)));

        MockHttpServletResponse response = new MockHttpServletResponse();
        invokeFilter(request, response);

        assertEquals(401, response.getStatus());
    }

    /**
     * 构造带完整签名头的请求，签名协议与后端 SandboxAuthSigner 一致。
     */
    @Test
    void testOversizedBodyRejectedByContentLength() throws Exception {
        MockHttpServletRequest request = withContentLength(
                buildSignedRequest(REQUEST_BODY, System.currentTimeMillis(), "nonce-big-" + System.nanoTime()),
                SandboxAuthFilter.MAX_BODY_BYTES + 1L);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(413, response.getStatus());
        assertNull(chain.getRequest());
    }

    @Test
    void testOversizedBodyWithoutContentLengthRejected() throws Exception {
        MockHttpServletRequest request = withContentLength(
                buildSignedRequest(REQUEST_BODY, System.currentTimeMillis(), "nonce-chunked-" + System.nanoTime()), -1L);
        request.setContent(new byte[SandboxAuthFilter.MAX_BODY_BYTES + 1]);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(413, response.getStatus());
        assertNull(chain.getRequest());
    }

    @Test
    void testHeadersAreCheckedBeforeTheBodyIsRead() throws Exception {
        // 没签名的大请求：读请求体之前就按缺请求头拒掉，不会读进内存
        MockHttpServletRequest request = withContentLength(
                new MockHttpServletRequest("POST", "/executeCode"), SandboxAuthFilter.MAX_BODY_BYTES + 1L);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        assertEquals(401, response.getStatus());
    }

    @Test
    void testSignatureCoversTheRawBytes() throws Exception {
        // 不是合法 UTF-8 的字节：以前先转成字符串再转回字节，算出来的摘要和对方签的不一样
        byte[] body = {'{', (byte) 0xff, (byte) 0xfe, '}'};
        long timestamp = System.currentTimeMillis();
        String nonce = "nonce-raw-" + System.nanoTime();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/executeCode");
        request.setContent(body);
        request.addHeader("X-Sandbox-Key-Id", KEY_ID);
        request.addHeader("X-Sandbox-Timestamp", String.valueOf(timestamp));
        request.addHeader("X-Sandbox-Nonce", nonce);
        request.addHeader("X-Sandbox-Signature", sign(timestamp + "\n" + nonce + "\n" + sha256Hex(body)));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
    }

    @Test
    void testForwardedBodyIsHandedOverOnce() throws Exception {
        MockHttpServletRequest request = buildSignedRequest(REQUEST_BODY, System.currentTimeMillis(),
                "nonce-once-" + System.nanoTime());
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);

        javax.servlet.ServletInputStream stream = chain.getRequest().getInputStream();
        byte[] buffer = new byte[REQUEST_BODY.getBytes(StandardCharsets.UTF_8).length + 16];
        int read = stream.read(buffer, 0, buffer.length);
        assertEquals(REQUEST_BODY, new String(buffer, 0, read, StandardCharsets.UTF_8));
        assertEquals(-1, stream.read(buffer, 0, buffer.length));
        assertTrue(stream.isFinished());
        // 和真的请求一样只能读一次：再取还是同一个流，读完就放掉了请求体
        assertSame(stream, chain.getRequest().getInputStream());
        assertEquals(0, stream.available());
    }

    private static MockHttpServletRequest withContentLength(MockHttpServletRequest source, long contentLength) {
        MockHttpServletRequest request = new MockHttpServletRequest(source.getMethod(), source.getRequestURI()) {
            @Override
            public long getContentLengthLong() {
                return contentLength;
            }
        };
        java.util.Collections.list(source.getHeaderNames()).forEach(name -> request.addHeader(name, source.getHeader(name)));
        request.setContent(new byte[]{'{', '}'});
        return request;
    }

    private MockHttpServletRequest buildSignedRequest(String body, long timestamp, String nonce)
            throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/executeCode");
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        request.addHeader("X-Sandbox-Key-Id", KEY_ID);
        request.addHeader("X-Sandbox-Timestamp", String.valueOf(timestamp));
        request.addHeader("X-Sandbox-Nonce", nonce);
        String canonical = timestamp + "\n" + nonce + "\n" + sha256Hex(body);
        request.addHeader("X-Sandbox-Signature", sign(canonical));
        return request;
    }

    private void invokeFilter(MockHttpServletRequest request, MockHttpServletResponse response) {
        try {
            filter.doFilter(request, response, new MockFilterChain());
        } catch (Exception e) {
            throw new AssertionError("Filter 执行失败", e);
        }
    }

    private static String sign(String canonical) throws Exception {
        byte[] der = Base64.getDecoder().decode(TEST_PRIVATE_KEY_BASE64);
        PrivateKey privateKey = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(der));
        Signature signature = Signature.getInstance("SHA256withECDSA");
        signature.initSign(privateKey);
        signature.update(canonical.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(signature.sign());
    }

    private static String sha256Hex(String content) throws Exception {
        return sha256Hex(content.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(byte[] content) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(content);
        StringBuilder builder = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            builder.append(Character.forDigit((b >> 4) & 0xF, 16))
                    .append(Character.forDigit(b & 0xF, 16));
        }
        return builder.toString();
    }
}
