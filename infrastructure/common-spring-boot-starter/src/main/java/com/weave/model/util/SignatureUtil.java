package com.weave.model.util;

import org.apache.commons.codec.binary.Hex;
import org.apache.commons.codec.digest.HmacAlgorithms;
import org.springframework.beans.factory.annotation.Value;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

public class SignatureUtil {

    /**
     * 签名内容与时间戳之间的分隔符，避免直接拼接产生歧义
     */
    private static final String TIMESTAMP_SEPARATOR = "|";

    /**
     * 内部密钥，用于生成和校验签名
     */
    @Value("${weave.internal.secret}")
    private String internalSecret;

    /**
     * 签名有效期（秒），签名生成后超过该时长即视为过期
     */
    @Value("${weave.jwt.expires:60}")
    private long expires;

    /**
     * 生成签名
     */
    public String calculateHmac(String data, long timestamp) {
        try {
            // 1. 获取 HmacSHA256 算法的 Mac 实例
            Mac mac = Mac.getInstance(HmacAlgorithms.HMAC_SHA_256.getName());

            // 2. 初始化密钥
            SecretKeySpec secretKeySpec = new SecretKeySpec(internalSecret.getBytes(StandardCharsets.UTF_8), HmacAlgorithms.HMAC_SHA_256.getName());
            mac.init(secretKeySpec);

            // 3. 计算签名并转换为十六进制字符串
            byte[] hmacBytes = mac.doFinal((data + TIMESTAMP_SEPARATOR + timestamp).getBytes(StandardCharsets.UTF_8));
            return Hex.encodeHexString(hmacBytes);

        } catch (Exception e) {
            throw new RuntimeException("计算 HmacSHA256 失败", e);
        }
    }

    /**
     * 校验签名
     */
    public boolean verifyHmac(String data, String signature, String timestamp) {
        if (signature == null || timestamp == null) {
            return false;
        }
        long signTimestamp;
        try {
            signTimestamp = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            return false;
        }
        // 1. 校验签名是否已过期
        if (System.currentTimeMillis() > signTimestamp + expires * 1000) {
            return false;
        }
        // 2. 用同一个时间戳重新计算签名并比较
        return calculateHmac(data, signTimestamp).equals(signature);
    }
}
