package com.weave.post.controller;

import com.weave.model.model.ApiResult;
import com.weave.post.model.dto.DraftDto;
import com.weave.post.model.dto.ReviewDto;
import com.weave.post.model.enums.DraftApiStatus;
import com.weave.post.model.vo.DraftVo;
import com.weave.post.service.DraftResourceService;
import com.weave.post.service.PostCommandService;
import com.weave.post.service.PostQueryService;
import com.weave.security.util.SecurityUtils;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * 草稿与审核流程的对外 HTTP 门面（/api/draft/**）。
 * <p>
 * 领域模型合并后不再有独立的 DraftService：草稿就是统一 Post 聚合的 DRAFT 状态，
 * 写操作委托 {@link PostCommandService}，读操作委托 {@link PostQueryService}。
 * <p>
 * 直传签发已下放到 file-service（{@code /api/file/**}），本服务不再提供
 * {@code /api/draft/file/**}；保存/更新草稿时先由 {@link DraftResourceService} 把
 * {@code tmp/} 对象转正并校验（事务外），再在本地事务里落库。
 * 路径、请求/响应字段保持不变，返回值里的 draftId 就是统一内容 ID。
 */
@Log4j2
@RestController
@RequestMapping("/api/draft")
@RequiredArgsConstructor
public class DraftController {

    private final PostCommandService postCommandService;
    private final PostQueryService postQueryService;
    private final DraftResourceService draftResourceService;

    /**
     * 保存草稿
     * POST /api/draft
     */
    @PostMapping
    @PreAuthorize("hasAnyRole('USER', 'OFFICER')")
    public ResponseEntity<ApiResult<Long>> saveDraft(@Valid @RequestBody DraftDto draftDto) {
        Long userId = SecurityUtils.getCurrentUserId();
        // 1) 事务外：tmp/ 对象转正 + 校验（含 stat 与类型/大小复核）
        DraftResourceService.ResolvedResources resolved =
                draftResourceService.resolve(userId, draftDto.getResPath());
        draftDto.setResPath(resolved.objectNames());
        // 2) 本地事务：写 post / post_resource，并标记引用
        Long draftId = postCommandService.saveDraft(userId, draftDto, resolved.infos());
        return ResponseEntity.ok(DraftApiStatus.SAVE_DRAFT_SUCCESS.response(draftId));
    }

    /**
     * 更新草稿
     * PUT /api/draft/{id}
     */
    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('USER', 'OFFICER')")
    public ResponseEntity<ApiResult<Void>> updateDraft(@PathVariable Long id, @Valid @RequestBody DraftDto draftDto) {
        Long userId = SecurityUtils.getCurrentUserId();
        DraftResourceService.ResolvedResources resolved =
                draftResourceService.resolve(userId, draftDto.getResPath());
        draftDto.setResPath(resolved.objectNames());
        postCommandService.updateDraft(id, userId, draftDto, resolved.infos());
        return ResponseEntity.ok(DraftApiStatus.UPDATE_SUCCESS.response());
    }

    /**
     * 删除草稿
     * DELETE /api/draft/{id}
     */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('USER', 'OFFICER')")
    public ResponseEntity<ApiResult<Void>> deleteDraft(@PathVariable Long id) {
        Long userId = SecurityUtils.getCurrentUserId();
        postCommandService.deleteDraft(id, userId);
        return ResponseEntity.ok(DraftApiStatus.DELETE_SUCCESS.response());
    }

    /**
     * 提交审核（草稿 -> 审核中）
     * PUT /api/draft/{id}/submit
     */
    @PutMapping("/{id}/submit")
    @PreAuthorize("hasAnyRole('USER', 'OFFICER')")
    public ResponseEntity<ApiResult<Void>> submitForReview(@PathVariable Long id) {
        Long userId = SecurityUtils.getCurrentUserId();
        postCommandService.submitForReview(id, userId);
        return ResponseEntity.ok(DraftApiStatus.SUBMIT_SUCCESS.response());
    }

    /**
     * 审核通过（审核中 -> 公开，同一行原地更新）
     * PUT /api/draft/{id}/approve
     */
    @PutMapping("/{id}/approve")
    @PreAuthorize("hasAnyRole('ADMIN', 'OFFICER')")
    public ResponseEntity<ApiResult<Void>> approve(@PathVariable Long id, @RequestBody(required = false) ReviewDto reviewDto) {
        Long reviewerId = SecurityUtils.getCurrentUserId();
        String remark = reviewDto == null ? null : reviewDto.getRemark();
        postCommandService.approve(id, reviewerId, remark);
        return ResponseEntity.ok(DraftApiStatus.APPROVE_SUCCESS.response());
    }

    /**
     * 审核驳回（审核中 -> 审核驳回）
     * PUT /api/draft/{id}/reject
     */
    @PutMapping("/{id}/reject")
    @PreAuthorize("hasAnyRole('ADMIN', 'OFFICER')")
    public ResponseEntity<ApiResult<Void>> reject(@PathVariable Long id, @RequestBody(required = false) ReviewDto reviewDto) {
        Long reviewerId = SecurityUtils.getCurrentUserId();
        String remark = reviewDto == null ? null : reviewDto.getRemark();
        postCommandService.reject(id, reviewerId, remark);
        return ResponseEntity.ok(DraftApiStatus.REJECT_SUCCESS.response());
    }

    /**
     * 获取当前用户的草稿详情
     * GET /api/draft
     */
    @GetMapping()
    @PreAuthorize("hasAnyRole('USER', 'OFFICER')")
    public ResponseEntity<ApiResult<DraftVo>> getDraftDetail() {
        Long userId = SecurityUtils.getCurrentUserId();
        DraftVo vo = postQueryService.getDraftDetail(userId);
        return ResponseEntity.ok(DraftApiStatus.SUCCESS.response(vo));
    }

    /**
     * 拉取一条待审核的帖子（抢占式领取，避免多人重复审核）
     * GET /api/draft/review/claim
     */
    @GetMapping("/review/claim")
    @PreAuthorize("hasAnyRole('ADMIN', 'OFFICER')")
    public ResponseEntity<ApiResult<DraftVo>> claimPendingDraft() {
        Long reviewerId = SecurityUtils.getCurrentUserId();
        DraftVo vo = postQueryService.claimPendingDraft(reviewerId);
        return ResponseEntity.ok(DraftApiStatus.SUCCESS.response(vo));
    }

    @GetMapping("/health")
    public ResponseEntity<String> healthCheck() {
        return ResponseEntity.ok("草稿服务运行正常");
    }
}
