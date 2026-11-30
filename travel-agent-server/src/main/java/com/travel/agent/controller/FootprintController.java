package com.travel.agent.controller;

import com.travel.agent.dto.ApiResponse;
import com.travel.agent.dto.FootprintDtos;
import com.travel.agent.dto.FootprintTransferDtos;
import com.travel.agent.entity.User;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.service.AuthService;
import com.travel.agent.service.FootprintService;
import com.travel.agent.service.FootprintStatsService;
import com.travel.agent.service.FootprintTransferService;
import com.travel.agent.util.Paging;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * 足迹（P1-1）：手工 CRUD、行程项补记、足迹照片、标签（V39）。
 *
 * <p>所有接口按登录用户隔离，归属校验在 {@link FootprintService}；路径里没有 tripId，
 * 因为足迹在删行程后仍然存在（tripId 只是可空关联）。
 */
@RestController
@RequiredArgsConstructor
public class FootprintController {

    private final FootprintService footprintService;
    private final FootprintStatsService footprintStatsService;
    private final FootprintTransferService footprintTransferService;
    private final AuthService authService;

    /**
     * 列表：tripId / city / year / province / keyword / tag 可选过滤，返回 data + pagination
     * （limit 默认 20、上限 200）。province 按省级行政区全称等值匹配（与 city 同口径，空白忽略）；
     * keyword 匹配地点名 / 城市 / 备注（包含匹配）；tag 按本人标签名等值匹配（忽略大小写，
     * 本人词表里没有的名字返回空页）。
     */
    @GetMapping("/api/footprints")
    public ApiResponse<List<FootprintDtos.FootprintResponse>> list(
            @RequestParam(required = false) Long tripId,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) String province,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String tag,
            @RequestParam(defaultValue = "" + Paging.DEFAULT_PAGE_LIMIT) int limit,
            @RequestParam(defaultValue = "0") int offset,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        int size = Paging.normalizeLimit(limit);
        int from = Paging.normalizeOffset(offset);
        var page = footprintService.list(user.getId(), tripId, city, year, province, keyword, tag, from, size);
        return ApiResponse.ok(page.getContent(), Paging.meta(page.getTotalElements(), size, from));
    }

    /**
     * 年度足迹计数：只含有数据的年份、年份倒序（前端年度回看的轴刻度）。
     * 字面量路径优先于 {@code /{id}}，不需要额外的路由处理。
     */
    @GetMapping("/api/footprints/years")
    public ApiResponse<List<FootprintDtos.FootprintYearCount>> years(Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(footprintService.years(user.getId()));
    }

    /**
     * 足迹统计（M3）：一次返回指标卡、省份/年度/交通三个维度与里程。
     * 里程按到访顺序的相邻坐标直线距离估算，无坐标足迹只计数（excludedCount）不参与里程。
     */
    @GetMapping("/api/footprints/stats")
    public ApiResponse<FootprintDtos.FootprintStatsResponse> stats(Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(footprintStatsService.stats(user.getId()));
    }

    /**
     * 导出本人足迹：format=json（完整快照，含标签与照片元数据）/ xlsx（中文表头，可当模板）。
     * 返回附件下载；文件不含照片二进制，导入不还原照片（见 capability-boundaries §1.7）。
     */
    @GetMapping("/api/footprints/export")
    public ResponseEntity<byte[]> export(@RequestParam(defaultValue = "json") String format,
                                         Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        String normalized = format == null ? "json" : format.trim().toLowerCase(Locale.ROOT);
        byte[] body;
        MediaType mediaType;
        String extension;
        if ("json".equals(normalized)) {
            body = footprintTransferService.exportJson(user);
            mediaType = MediaType.APPLICATION_JSON;
            extension = "json";
        } else if ("xlsx".equals(normalized)) {
            body = footprintTransferService.exportXlsx(user);
            mediaType = MediaType.parseMediaType(
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
            extension = "xlsx";
        } else {
            throw new BusinessException(400, "format 只支持 json / xlsx");
        }
        String filename = footprintTransferService.exportFilename(user.getUsername(), extension);
        return ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(filename, StandardCharsets.UTF_8)
                                .build()
                                .toString())
                .body(body);
    }

    /**
     * 导入足迹：multipart + mode=dryrun|skip|overwrite。
     * dryrun 只预览；skip 逐行容错；overwrite 先校验全部行，任何失败整体回滚。
     * JSON 只接受本人导出（username 不符 403）；xlsx 没有来源身份，但 tripId 逐行校验归属。
     */
    @PostMapping("/api/footprints/import")
    public ApiResponse<FootprintTransferDtos.ImportReport> importFootprints(
            @RequestParam("file") MultipartFile file,
            @RequestParam(defaultValue = "dryrun") String mode,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(footprintTransferService.importFile(user, file, mode));
    }

    /** 标签联想：只返回本人词表，按使用频次降序，最多 10 条（供表单与筛选栏补全） */
    @GetMapping("/api/tags")
    public ApiResponse<List<FootprintDtos.TagResponse>> tags(
            @RequestParam(required = false) String keyword, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(footprintService.suggestTags(user.getId(), keyword));
    }

    /** 删除标签：只解绑足迹，不删足迹；非本人标签一律 404（不泄漏存在性） */
    @DeleteMapping("/api/tags/{id}")
    public ApiResponse<Void> deleteTag(@PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        footprintService.deleteTag(id, user.getId());
        return ApiResponse.ok(null);
    }

    @PostMapping("/api/footprints")
    public ApiResponse<FootprintDtos.FootprintResponse> create(
            @Valid @RequestBody FootprintDtos.FootprintRequest request, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(footprintService.create(user.getId(), request));
    }

    @GetMapping("/api/footprints/{id}")
    public ApiResponse<FootprintDtos.FootprintResponse> get(@PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(footprintService.get(id, user.getId()));
    }

    @PutMapping("/api/footprints/{id}")
    public ApiResponse<FootprintDtos.FootprintResponse> update(
            @PathVariable Long id,
            @Valid @RequestBody FootprintDtos.FootprintRequest request,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(footprintService.update(id, user.getId(), request));
    }

    @DeleteMapping("/api/footprints/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        footprintService.delete(id, user.getId());
        return ApiResponse.ok(null);
    }

    /** 把一条行程项同步成足迹（幂等）：完成打卡会自动生成，这里用于历史行程补记 */
    @PostMapping("/api/footprints/from-itinerary/{itemId}")
    public ApiResponse<FootprintDtos.FootprintResponse> fromItinerary(
            @PathVariable Long itemId, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(footprintService.createFromItinerary(user.getId(), itemId));
    }

    @PostMapping("/api/footprints/{id}/photos")
    public ApiResponse<FootprintDtos.FootprintPhotoResponse> uploadPhoto(
            @PathVariable Long id,
            @RequestParam("file") MultipartFile file,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(FootprintDtos.FootprintPhotoResponse.from(
                footprintService.uploadPhoto(id, user.getId(), file)));
    }

    @GetMapping("/api/footprints/{id}/photos")
    public ApiResponse<List<FootprintDtos.FootprintPhotoResponse>> listPhotos(
            @PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(footprintService.listPhotos(id, user.getId()).stream()
                .map(FootprintDtos.FootprintPhotoResponse::from)
                .toList());
    }

    @DeleteMapping("/api/footprint-photos/{id}")
    public ApiResponse<Void> deletePhoto(@PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        footprintService.deletePhoto(id, user.getId());
        return ApiResponse.ok(null);
    }

    /**
     * 照片：默认原图，{@code ?variant=thumb} 取缩略图（缺失时服务端懒生成）。
     * &lt;img&gt; 不能自定义请求头，可用 {@code ?ticket=}（media-read）兜底认证。
     */
    @GetMapping("/api/footprint-photos/{id}/raw")
    public ResponseEntity<Resource> rawPhoto(@PathVariable Long id,
                                             @RequestParam(defaultValue = "orig") String variant,
                                             Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        FootprintService.StoredPhoto stored = footprintService.fileFor(id, user.getId(), variant);
        return MediaRawResponse.of(stored.contentType(), stored.resource());
    }
}