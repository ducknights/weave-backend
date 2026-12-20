package com.weave.post.task;

import com.weave.post.service.DraftResourceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 已转正对象清理任务：删除超过保留期仍未被草稿/帖子引用的正式对象。
 * <p>
 * 只处理"转正成功但业务没落库"这一类正式前缀孤儿；前端直传后放弃的对象停在
 * {@code tmp/} 下，由对象存储的桶生命周期兜底，不会走到这里。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DraftUploadCleanupTask {

    private final DraftResourceService draftResourceService;

    @Scheduled(cron = "${weave.file.direct-upload.cleanup-cron:0 0 4 * * ?}")
    public void cleanupExpiredUploads() {
        try {
            int count = draftResourceService.cleanupExpired();
            if (count > 0) {
                log.info("已转正对象清理完成，共清理 {} 个", count);
            }
        } catch (Exception e) {
            log.error("已转正对象清理任务执行失败", e);
        }
    }
}
