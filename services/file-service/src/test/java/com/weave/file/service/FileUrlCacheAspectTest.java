package com.weave.file.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.weave.minio.util.MinioUtil;
import com.weave.redis.aspect.CacheAspect;
import com.weave.redis.util.RedisUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 验证 {@link FileUrlCacheService} 上的 {@code @RedisCacheable} 真的生效。
 * <p>
 * 不依赖真实 Redis / MinIO：用 {@link AspectJProxyFactory} 把切面织进代理，
 * Redis 与 MinIO 都是 mock。它盯的是四件容易悄悄坏掉的事：
 * <ol>
 *   <li>注解被代理（不是同类内部调用，否则 AOP 直接失效、每次都重新签名）；</li>
 *   <li>SpEL {@code #key} 能解析出参数名（依赖编译期 {@code -parameters}）；</li>
 *   <li>缓存 key 只有对象 Key，<b>不含有效期</b>（有效期是服务端常量，不该让它污染 key 空间）；</li>
 *   <li>命中缓存时不再调用 MinIO。</li>
 * </ol>
 */
class FileUrlCacheAspectTest {

    private static final String KEY = "res/1001/202412/6f1c2d9e.jpg";
    private static final String SIGNED = "http://localhost:9000/post/res/1001/202412/6f1c2d9e.jpg?X-Amz-Signature=abc";

    private MinioUtil minioUtil;
    private RedisUtil redisUtil;
    private FileUrlCacheService proxy;

    @BeforeEach
    void setUp() throws InterruptedException {
        minioUtil = mock(MinioUtil.class);
        redisUtil = mock(RedisUtil.class);
        RedissonClient redissonClient = mock(RedissonClient.class);
        RLock lock = mock(RLock.class);
        when(redissonClient.getLock(anyString())).thenReturn(lock);
        when(lock.tryLock()).thenReturn(true);
        when(lock.isHeldByCurrentThread()).thenReturn(true);
        when(minioUtil.getPresignedUrl(anyString(), anyInt())).thenReturn(SIGNED);

        AspectJProxyFactory factory = new AspectJProxyFactory(new FileUrlCacheService(minioUtil));
        factory.addAspect(new CacheAspect(redisUtil, new ObjectMapper(), redissonClient));
        proxy = factory.getProxy();
    }

    @Test
    @DisplayName("未命中：签名一次并把结果写进缓存，有效期用服务端常量")
    void missSignsOnceWithServerSideExpiry() {
        assertThat(proxy.sign(KEY)).isEqualTo(SIGNED);

        verify(minioUtil, times(1))
                .getPresignedUrl(KEY, FileUrlCacheService.URL_EXPIRY_SECONDS);
    }

    @Test
    @DisplayName("缓存 key 只有对象 Key，不含有效期")
    void cacheKeyHasNoExpiry() {
        proxy.sign(KEY);

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        // isRandom 由注解默认值（true，加抖动防雪崩）决定，与本用例关心的"key 不含有效期"无关
        verify(redisUtil).set(keyCaptor.capture(), eq(SIGNED), any(Duration.class), anyBoolean());
        String cacheKey = keyCaptor.getValue();
        assertThat(cacheKey).endsWith(KEY);
        assertThat(cacheKey)
                .as("有效期固定且由服务端决定；一旦进了 key，客户端就能靠传不同值制造缓存碎片")
                .doesNotContain(String.valueOf(FileUrlCacheService.URL_EXPIRY_SECONDS));
    }

    @Test
    @DisplayName("命中：直接返回缓存值，不再调用 MinIO")
    void hitSkipsSigning() {
        when(redisUtil.get(anyString(), any(com.fasterxml.jackson.databind.JavaType.class))).thenReturn(SIGNED);

        assertThat(proxy.sign(KEY)).isEqualTo(SIGNED);
        verifyNoInteractions(minioUtil);
    }
}
