package com.weave.minio.util;

import com.google.common.collect.HashMultimap;
import com.google.common.collect.Multimap;
import com.weave.minio.config.MinioConfig;
import io.minio.*;
import io.minio.MinioAsyncClient;
import io.minio.errors.ErrorResponseException;
import io.minio.http.Method;
import io.minio.messages.Part;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

@Slf4j
public class MinioUtil {

    /**
     * 预签名 URL 最长有效期：7 天（S3/MinIO 限制）
     */
    private static final int MAX_PRESIGN_EXPIRY_SECONDS = (int) TimeUnit.DAYS.toSeconds(7);

    private static final String HEADER_CONTENT_TYPE = "Content-Type";

    private static final String QUERY_UPLOAD_ID = "uploadId";

    private static final String QUERY_PART_NUMBER = "partNumber";

    /**
     * 服务端内部操作客户端（put/get/stat/remove），使用内网 endpoint
     */
    private final MinioClient minioClient;

    /**
     * 预签名客户端，使用浏览器可达的 public endpoint
     */
    private final MinioClient presignClient;

    /**
     * 异步客户端：MinIO Java SDK 8.6.0 只在 {@link MinioAsyncClient} 上公开分片能力的入口，
     * 同步的 {@link MinioClient} 没有 create/complete/abortMultipartUpload。
     * 分片操作本身只传元数据，用内网 endpoint 在服务端完成即可。
     */
    private final MinioAsyncClient asyncClient;

    private final MinioConfig minioConfig;

    public MinioUtil(MinioClient minioClient, MinioClient presignClient,
                     MinioAsyncClient asyncClient, MinioConfig minioConfig) {
        this.minioClient = minioClient;
        this.presignClient = presignClient;
        this.asyncClient = asyncClient;
        this.minioConfig = minioConfig;
    }

    /**
     * 获取文件流
     */
    public InputStream getFile(String bucketName, String objectName) {
        try {
            return minioClient.getObject(
                    GetObjectArgs.builder()
                            .bucket(bucketName)
                            .object(objectName)
                            .build());
        } catch (Exception e) {
            log.error("获取文件失败：[{}] -> [{}]", bucketName, objectName, e);
            throw new RuntimeException("获取文件失败：" + e.getMessage(), e);
        }
    }

    /**
     * 获取文件流（使用默认桶）
     */
    public InputStream getFile(String objectName) {
        return getFile(minioConfig.getBucket(), objectName);
    }

    /**
     * 删除文件
     */
    public boolean deleteFile(String bucketName, String objectName) {
        try {
            minioClient.removeObject(
                    RemoveObjectArgs.builder()
                            .bucket(bucketName)
                            .object(objectName)
                            .build());
            log.info("文件删除成功：[{}] -> [{}]", bucketName, objectName);
            return true;
        } catch (Exception e) {
            log.error("文件删除失败：[{}] -> [{}]", bucketName, objectName, e);
            return false;
        }
    }

    /**
     * 删除文件（使用默认桶）
     */
    public boolean deleteFile(String objectName) {
        return deleteFile(minioConfig.getBucket(), objectName);
    }

    /**
     * 获取文件元信息（用于直传后校验）
     *
     * @return 对象不存在时返回 {@code null}
     */
    public StatObjectResponse statObject(String objectName) {
        return statObject(minioConfig.getBucket(), objectName);
    }

    /**
     * 复制对象（同桶）。
     * <p>
     * 用于把 {@code tmp/} 下的临时对象"转正"到正式前缀。S3/MinIO 的 copy 是
     * 服务端操作，字节不经过本进程，因此大视频也不会占用应用内存或带宽。
     * <p>
     * 语义上要求先 copy 成功再删源对象；源对象不存在时抛异常，由调用方判定为"未上传成功"。
     *
     * @param sourceObject 源对象 Key
     * @param targetObject 目标对象 Key
     */
    public void copyObject(String sourceObject, String targetObject) {
        copyObject(minioConfig.getBucket(), sourceObject, targetObject);
    }

    /**
     * 复制对象（指定桶）
     */
    public void copyObject(String bucketName, String sourceObject, String targetObject) {
        if (sourceObject == null || sourceObject.isBlank()
                || targetObject == null || targetObject.isBlank()) {
            throw new IllegalArgumentException("源/目标对象 Key 不能为空");
        }
        try {
            minioClient.copyObject(
                    CopyObjectArgs.builder()
                            .bucket(bucketName)
                            .object(targetObject)
                            .source(CopySource.builder()
                                    .bucket(bucketName)
                                    .object(sourceObject)
                                    .build())
                            .build());
            log.info("对象复制成功：[{}] -> [{}]", sourceObject, targetObject);
        } catch (Exception e) {
            log.error("对象复制失败：[{}] -> [{}]", sourceObject, targetObject, e);
            throw new RuntimeException("对象复制失败：" + e.getMessage(), e);
        }
    }

    /**
     * 获取文件元信息
     *
     * @return 对象不存在时返回 {@code null}
     */
    public StatObjectResponse statObject(String bucketName, String objectName) {
        try {
            return minioClient.statObject(
                    StatObjectArgs.builder()
                            .bucket(bucketName)
                            .object(objectName)
                            .build());
        } catch (ErrorResponseException e) {
            String code = e.errorResponse() == null ? null : e.errorResponse().code();
            if ("NoSuchKey".equals(code) || "NoSuchObject".equals(code)) {
                return null;
            }
            log.error("获取文件元信息失败：[{}] -> [{}]", bucketName, objectName, e);
            throw new RuntimeException("获取文件元信息失败：" + e.getMessage(), e);
        } catch (Exception e) {
            log.error("获取文件元信息失败：[{}] -> [{}]", bucketName, objectName, e);
            throw new RuntimeException("获取文件元信息失败：" + e.getMessage(), e);
        }
    }

    /**
     * 生成上传预签名 URL（PUT）
     * <p>
     * 注意：{@code Content-Type} 会参与签名，客户端上传时必须发送完全一致的请求头，
     * 否则 MinIO 会返回 403。
     *
     * @param objectName  对象 Key
     * @param contentType 文件 MIME 类型
     * @param expiry      有效期（秒），1 秒 ~ 7 天
     */
    public String presignPut(String objectName, String contentType, int expiry) {
        if (contentType == null || contentType.isBlank()) {
            throw new IllegalArgumentException("contentType 不能为空");
        }
        int effectiveExpiry = Math.min(Math.max(expiry, 1), MAX_PRESIGN_EXPIRY_SECONDS);
        try {
            return presignClient.getPresignedObjectUrl(
                    GetPresignedObjectUrlArgs.builder()
                            .method(Method.PUT)
                            .bucket(minioConfig.getBucket())
                            .object(objectName)
                            .region(minioConfig.getRegion())
                            .expiry(effectiveExpiry, TimeUnit.SECONDS)
                            .extraHeaders(Map.of(HEADER_CONTENT_TYPE, contentType))
                            .build());
        } catch (Exception e) {
            log.error("生成上传 URL 失败：[{}]", objectName, e);
            throw new RuntimeException("生成上传 URL 失败：" + e.getMessage(), e);
        }
    }

    /**
     * 获取文件 URL（临时链接）
     */
    public String getPresignedUrl(String bucketName, String objectName, int expiry) {
        try {
            return presignClient.getPresignedObjectUrl(
                    GetPresignedObjectUrlArgs.builder()
                            .method(Method.GET)
                            .bucket(bucketName)
                            .object(objectName)
                            .region(minioConfig.getRegion())
                            .expiry(expiry, TimeUnit.SECONDS)
                            .build());
        } catch (Exception e) {
            log.error("获取文件 URL 失败：[{}] -> [{}]", bucketName, objectName, e);
            throw new RuntimeException("获取文件 URL 失败：" + e.getMessage(), e);
        }
    }

    /**
     * 获取文件 URL（使用默认桶）
     */
    public String getPresignedUrl(String objectName, int expiry) {
        return getPresignedUrl(minioConfig.getBucket(), objectName, expiry);
    }

    // ==================== 分片（multipart）上传 ====================
    //
    // 大文件直传流程：
    //   1. 服务端 createMultipartUpload 拿到 uploadId（只发元数据，不传字节）
    //   2. 服务端为每个分片签发 PUT URL（presignUploadPart）
    //   3. 浏览器把文件切片，逐片 PUT 到对应 URL，响应头 ETag 即该分片的校验值
    //   4. 服务端 completeMultipartUpload 提交分片清单，MinIO 拼装成完整对象
    //
    // 注意：S3/MinIO 要求除最后一片外每片不小于 5 MiB，分片数上限 10000，
    // 这两条约束由调用方（业务服务）保证。

    /**
     * 初始化分片上传。
     *
     * @param objectName  最终对象 Key
     * @param contentType 对象 MIME 类型，完成上传后成为对象的 Content-Type
     * @return MinIO 返回的 uploadId，后续所有分片操作都要带上
     */
    public String createMultipartUpload(String objectName, String contentType) {
        if (contentType == null || contentType.isBlank()) {
            throw new IllegalArgumentException("contentType 不能为空");
        }
        Multimap<String, String> headers = HashMultimap.create();
        headers.put(HEADER_CONTENT_TYPE, contentType);
        Multimap<String, String> noQueryParams = HashMultimap.create();
        try {
            CreateMultipartUploadResponse response = await(asyncClient.createMultipartUploadAsync(
                    minioConfig.getBucket(),
                    minioConfig.getRegion(),
                    objectName,
                    headers,
                    noQueryParams));
            String uploadId = response == null || response.result() == null
                    ? null : response.result().uploadId();
            if (uploadId == null || uploadId.isBlank()) {
                throw new IllegalStateException("MinIO 未返回 uploadId");
            }
            log.info("初始化分片上传成功：[{}] -> uploadId={}", objectName, uploadId);
            return uploadId;
        } catch (Exception e) {
            log.error("初始化分片上传失败：[{}]", objectName, e);
            throw new RuntimeException("初始化分片上传失败：" + e.getMessage(), e);
        }
    }

    /**
     * 为单个分片签发上传 URL（UploadPart）。
     * <p>
     * {@code partNumber} 从 1 开始，与 {@code uploadId} 一起参与签名，
     * 因此每个分片的 URL 不同、且只能上传对应分片的字节。
     * <p>
     * 与 {@link #presignPut} 不同，这里不把 {@code Content-Type} 纳入签名：
     * 分片请求的 Content-Type 不参与对象元数据，浏览器可自由发送。
     *
     * @param objectName 最终对象 Key
     * @param uploadId   初始化时返回的 uploadId
     * @param partNumber 分片序号，从 1 开始
     * @param expiry     有效期（秒），1 秒 ~ 7 天
     */
    public String presignUploadPart(String objectName, String uploadId, int partNumber, int expiry) {
        if (uploadId == null || uploadId.isBlank()) {
            throw new IllegalArgumentException("uploadId 不能为空");
        }
        if (partNumber < 1) {
            throw new IllegalArgumentException("partNumber 从 1 开始");
        }
        int effectiveExpiry = Math.min(Math.max(expiry, 1), MAX_PRESIGN_EXPIRY_SECONDS);
        Map<String, String> queryParams = Map.of(
                QUERY_UPLOAD_ID, uploadId,
                QUERY_PART_NUMBER, String.valueOf(partNumber));
        try {
            return presignClient.getPresignedObjectUrl(
                    GetPresignedObjectUrlArgs.builder()
                            .method(Method.PUT)
                            .bucket(minioConfig.getBucket())
                            .object(objectName)
                            .region(minioConfig.getRegion())
                            .expiry(effectiveExpiry, TimeUnit.SECONDS)
                            .extraQueryParams(queryParams)
                            .build());
        } catch (Exception e) {
            log.error("生成分片上传 URL 失败：[{}] partNumber={}", objectName, partNumber, e);
            throw new RuntimeException("生成分片上传 URL 失败：" + e.getMessage(), e);
        }
    }

    /**
     * 提交分片清单，完成分片上传。
     *
     * @param objectName 最终对象 Key
     * @param uploadId   初始化时返回的 uploadId
     * @param parts      分片清单（序号 + 浏览器拿到的 ETag），内部会按序号升序排列
     */
    public void completeMultipartUpload(String objectName, String uploadId, List<Part> parts) {
        if (parts == null || parts.isEmpty()) {
            throw new IllegalArgumentException("分片清单不能为空");
        }
        try {
            Part[] sorted = parts.stream()
                    .sorted(Comparator.comparingInt(Part::partNumber))
                    .toArray(Part[]::new);
            Multimap<String, String> noHeaders = HashMultimap.create();
            Multimap<String, String> noQueryParams = HashMultimap.create();
            ObjectWriteResponse response = await(asyncClient.completeMultipartUploadAsync(
                    minioConfig.getBucket(),
                    minioConfig.getRegion(),
                    objectName,
                    uploadId,
                    sorted,
                    noHeaders,
                    noQueryParams));
            log.info("完成分片上传：[{}]，分片数={}，etag={}",
                    objectName, sorted.length, response == null ? null : response.etag());
        } catch (Exception e) {
            log.error("完成分片上传失败：[{}] uploadId={}", objectName, uploadId, e);
            throw new RuntimeException("完成分片上传失败：" + e.getMessage(), e);
        }
    }

    /**
     * 放弃分片上传，释放 MinIO 侧已上传的分片。
     * <p>
     * 对象不会出现在桶里；已上传的分片由 MinIO 在 abort 后清理。
     */
    public void abortMultipartUpload(String objectName, String uploadId) {
        if (uploadId == null || uploadId.isBlank()) {
            throw new IllegalArgumentException("uploadId 不能为空");
        }
        try {
            Multimap<String, String> noHeaders = HashMultimap.create();
            Multimap<String, String> noQueryParams = HashMultimap.create();
            await(asyncClient.abortMultipartUploadAsync(
                    minioConfig.getBucket(),
                    minioConfig.getRegion(),
                    objectName,
                    uploadId,
                    noHeaders,
                    noQueryParams));
            log.info("已放弃分片上传：[{}] uploadId={}", objectName, uploadId);
        } catch (Exception e) {
            log.error("放弃分片上传失败：[{}] uploadId={}", objectName, uploadId, e);
            throw new RuntimeException("放弃分片上传失败：" + e.getMessage(), e);
        }
    }

    /**
     * MinIO Java SDK 8.6.0 只把分片操作暴露在 {@link MinioAsyncClient} 上（同步版本是
     * {@code S3Base} 的 protected 方法，{@link MinioClient} 根本没继承它），
     * 因此这里调用异步 API 后同步等待结果。这些调用只发元数据，不会阻塞传输大字节。
     */
    private <T> T await(CompletableFuture<T> future) throws ExecutionException, InterruptedException {
        try {
            return future.get();
        } catch (InterruptedException e) {
            // 恢复中断标记，交给上层决定是否退出
            Thread.currentThread().interrupt();
            throw e;
        }
    }
}
