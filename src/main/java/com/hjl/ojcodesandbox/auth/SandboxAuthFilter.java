package com.hjl.ojcodesandbox.auth;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.servlet.*;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletRequestWrapper;
import javax.servlet.http.HttpServletResponse;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 沙箱调用鉴权过滤器，与 oj-backend 的 {@code SandboxAuthSigner} 配套的验签端。
 *
 * <p>校验顺序：
 * <ol>
 *     <li>四个请求头齐全</li>
 *     <li>key-id 与配置一致</li>
 *     <li>timestamp 落在 ±clock-skew 时间窗内</li>
 *     <li>读请求体，最多 {@link #MAX_BODY_BYTES}，超了返回 413</li>
 *     <li>nonce 在本服务未被使用过（内存缓存，超窗自动清理）</li>
 *     <li>重算请求体 SHA-256、重建规范化字符串，ECDSA 公钥验签</li>
 * </ol>
 * 其余失败返回 401。规范化字符串协议为 {@code timestamp \n nonce \n sha256Hex(body)}，
 * 与后端 {@code SandboxAuthSigner.buildCanonicalString} 严格一致；摘要按收到的原始字节算。
 *
 * <p>请求头查过了才读请求体：读之前还不知道是谁发的，没有签名的人发不出能读进内存的请求。
 *
 * <p>Java 8 / Spring Boot 2.7（javax.servlet）兼容，无第三方依赖，
 * 由 Spring Boot 自动注册 Filter Bean。
 */
@Component
public class SandboxAuthFilter implements Filter, InitializingBean {

    private static final String HEADER_KEY_ID = "X-Sandbox-Key-Id";
    private static final String HEADER_TIMESTAMP = "X-Sandbox-Timestamp";
    private static final String HEADER_NONCE = "X-Sandbox-Nonce";
    private static final String HEADER_SIGNATURE = "X-Sandbox-Signature";

    /**
     * 探活端点，无需鉴权。
     */
    private static final String HEALTH_PATH = "/health";

    /**
     * 请求体最多这么大：后端一次最多发 16MB 用例输入，JSON 转义（引号、换行）后最多翻一倍，再加代码。
     * 验签要先把请求体读进内存，不设上限的话一个大请求就能把沙箱的堆撑爆
     */
    static final int MAX_BODY_BYTES = 40 * 1024 * 1024;

    /**
     * 过渡开关：后端切换为签名调用后置为 true（两侧同批切换），false 期间放行所有请求。
     */
    @Value("${codesandbox.auth.enabled:true}")
    private boolean enabled;

    @Value("${codesandbox.auth.key-id}")
    private String keyId;

    @Value("${codesandbox.auth.public-key}")
    private String publicKeyConfig;

    /**
     * 时间窗（秒），两端需要 NTP 校时，默认 ±5 分钟。
     */
    @Value("${codesandbox.auth.clock-skew:300}")
    private long clockSkewSeconds;

    private PublicKey publicKey;

    /**
     * nonce → 首次出现时间，仅缓存时间窗内的条目，窗口外自动清理。
     */
    private final Map<String, Long> nonceCache = new ConcurrentHashMap<>();

    /**
     * 用 InitializingBean 而非 @PostConstruct：嵌入式 Tomcat 实例化 Filter 时会对注解做扫描，javax.annotation 在 fat jar 类加载下会报错。
     */
    @Override
    public void afterPropertiesSet() throws GeneralSecurityException {
        byte[] der = Base64.getDecoder().decode(stripPemArmor(publicKeyConfig).replaceAll("\\s+", ""));
        this.publicKey = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(der));
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest httpRequest = (HttpServletRequest) request;
        HttpServletResponse httpResponse = (HttpServletResponse) response;

        if (!enabled) {
            chain.doFilter(request, response);
            return;
        }
        // 探活端点放行（install.sh 健康检查、监控探针依赖）
        if (HEALTH_PATH.equals(httpRequest.getRequestURI())) {
            chain.doFilter(request, response);
            return;
        }

        long now = System.currentTimeMillis();
        long windowMillis = clockSkewSeconds * 1000L;

        String requestKeyId = httpRequest.getHeader(HEADER_KEY_ID);
        String timestampHeader = httpRequest.getHeader(HEADER_TIMESTAMP);
        String nonce = httpRequest.getHeader(HEADER_NONCE);
        String signatureHeader = httpRequest.getHeader(HEADER_SIGNATURE);

        if (requestKeyId == null || timestampHeader == null || nonce == null || signatureHeader == null) {
            reject(httpResponse, "missing auth header");
            return;
        }
        if (!keyId.equals(requestKeyId)) {
            reject(httpResponse, "unknown key id");
            return;
        }
        long timestamp;
        try {
            timestamp = Long.parseLong(timestampHeader);
        } catch (NumberFormatException e) {
            reject(httpResponse, "invalid timestamp");
            return;
        }
        // 用一对比较避免极端值下 Math.abs 溢出；时间窗只是廉价前置过滤，最终防线是验签
        if (timestamp < now - windowMillis || timestamp > now + windowMillis) {
            reject(httpResponse, "expired request");
            return;
        }

        // 请求体流只能读一次：读成字节验签，再包一层交给下游的 @RequestBody
        byte[] body = readBody(httpRequest);
        if (body == null) {
            httpResponse.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
            httpResponse.setContentType("application/json;charset=UTF-8");
            httpResponse.getWriter().write("{\"code\":413,\"message\":\"request body too large\"}");
            return;
        }
        pruneExpiredNonces(now, windowMillis);
        if (nonceCache.putIfAbsent(nonce, now) != null) {
            reject(httpResponse, "replayed request");
            return;
        }

        String canonical = timestamp + "\n" + nonce + "\n" + sha256Hex(body);
        try {
            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initVerify(publicKey);
            signature.update(canonical.getBytes(StandardCharsets.UTF_8));
            if (!signature.verify(Base64.getDecoder().decode(signatureHeader))) {
                reject(httpResponse, "invalid signature");
                return;
            }
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            reject(httpResponse, "invalid signature");
            return;
        }

        chain.doFilter(new BodyCachingRequestWrapper(httpRequest, body), response);
    }

    private void reject(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":401,\"message\":\"unauthorized: " + message + "\"}");
    }

    private void pruneExpiredNonces(long now, long windowMillis) {
        Iterator<Map.Entry<String, Long>> iterator = nonceCache.entrySet().iterator();
        while (iterator.hasNext()) {
            if (now - iterator.next().getValue() > windowMillis) {
                iterator.remove();
            }
        }
    }

    private static String sha256Hex(byte[] content) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(content);
            StringBuilder builder = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                builder.append(Character.forDigit((b >> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return builder.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", e);
        }
    }

    private static String stripPemArmor(String encodedKey) {
        String trimmed = encodedKey == null ? "" : encodedKey.trim();
        if (trimmed.startsWith("-----BEGIN")) {
            int headerEnd = trimmed.indexOf('\n');
            int footerStart = trimmed.indexOf("-----END");
            if (headerEnd < 0 || footerStart < 0) {
                throw new IllegalArgumentException("PEM 格式不完整");
            }
            return trimmed.substring(headerEnd + 1, footerStart);
        }
        return trimmed;
    }

    /**
     * 读请求体：有 Content-Length 时按长度一次读完（不经过逐步扩容的缓冲区）；超过 MAX_BODY_BYTES 返回 null
     */
    static byte[] readBody(HttpServletRequest request) throws IOException {
        long declared = request.getContentLengthLong();
        if (declared > MAX_BODY_BYTES) {
            return null;
        }
        InputStream input = request.getInputStream();
        if (declared >= 0) {
            byte[] body = new byte[(int) declared];
            int read = 0;
            while (read < body.length) {
                int count = input.read(body, read, body.length - read);
                if (count < 0) {
                    throw new EOFException("request body ended after " + read + " of " + declared + " bytes");
                }
                read += count;
            }
            return body;
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int count;
        while ((count = input.read(chunk)) != -1) {
            if (buffer.size() + count > MAX_BODY_BYTES) {
                return null;
            }
            buffer.write(chunk, 0, count);
        }
        return buffer.toByteArray();
    }

    /**
     * 把验过签的请求体交给下游的 @RequestBody。请求体只交出去一次，读完（或流关掉）就放掉：
     * 一个请求要跑几十秒，不能一直占着十几 MB 的堆
     */
    static class BodyCachingRequestWrapper extends HttpServletRequestWrapper {

        private byte[] body;

        private BodyInputStream stream;

        BodyCachingRequestWrapper(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            if (stream == null) {
                stream = new BodyInputStream(body);
                body = null;
            }
            return stream;
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }

    static final class BodyInputStream extends ServletInputStream {

        private byte[] data;

        private int position;

        BodyInputStream(byte[] data) {
            this.data = data;
        }

        @Override
        public int read() {
            if (data == null || position >= data.length) {
                data = null;
                return -1;
            }
            return data[position++] & 0xFF;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            if (length == 0) {
                return 0;
            }
            if (data == null || position >= data.length) {
                data = null;
                return -1;
            }
            int count = Math.min(length, data.length - position);
            System.arraycopy(data, position, buffer, offset, count);
            position += count;
            return count;
        }

        @Override
        public int available() {
            return data == null ? 0 : data.length - position;
        }

        @Override
        public boolean isFinished() {
            return data == null || position >= data.length;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            // 同步读取，无需监听器
        }

        @Override
        public void close() {
            data = null;
        }
    }
}
