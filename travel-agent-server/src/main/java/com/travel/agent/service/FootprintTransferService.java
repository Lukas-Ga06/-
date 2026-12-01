package com.travel.agent.service;

import com.alibaba.excel.EasyExcel;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.dto.FootprintDtos;
import com.travel.agent.dto.FootprintTransferDtos;
import com.travel.agent.entity.Footprint;
import com.travel.agent.entity.User;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.repository.FootprintPhotoRepository;
import com.travel.agent.repository.FootprintRepository;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 足迹导入导出（M5）。
 *
 * <p>边界与语义：
 * <ul>
 *   <li>JSON 快照含 V38 全字段 + 标签 + 照片元数据（存储 key），**不含照片二进制**；导入不还原照片。</li>
 *   <li>导入按「到访时间 + 城市 + 地点」匹配已有足迹：skip 保留旧行、overwrite 整行替换。</li>
 *   <li>dryrun 只预览计数不写库；skip 逐行容错（失败行进 errors，不回滚已成功的行）；
 *       overwrite 先在内存里校验全部行，任何一行失败则整体回滚、不写任何数据。</li>
 *   <li>导入只作用于当前登录用户；JSON 的 username 与当前用户不一致 → 403；tripId 逐行做归属校验。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class FootprintTransferService {

    public static final String MODE_DRYRUN = "dryrun";
    public static final String MODE_SKIP = "skip";
    public static final String MODE_OVERWRITE = "overwrite";
    public static final long MAX_IMPORT_BYTES = 10L * 1024 * 1024;
    private static final int MAX_IMPORT_ROWS = 5000;
    private static final DateTimeFormatter VISITED_AT_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final FootprintService footprintService;
    private final FootprintRepository footprintRepository;
    private final FootprintPhotoRepository photoRepository;
    private final ObjectMapper objectMapper;
    private final Validator validator;
    private final PlatformTransactionManager transactionManager;

    // ---------- 导出 ----------

    public byte[] exportJson(User user) {
        FootprintTransferDtos.ExportBundle bundle = FootprintTransferDtos.ExportBundle.builder()
                .formatVersion(FootprintTransferDtos.FORMAT_VERSION)
                .exportedAt(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
                .username(user.getUsername())
                .count(0)
                .footprints(List.of())
                .build();
        List<FootprintTransferDtos.ExportRow> rows = exportRows(user.getId());
        bundle.setCount(rows.size());
        bundle.setFootprints(rows);
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(bundle);
        } catch (IOException e) {
            throw new BusinessException(500, "导出 JSON 失败，请稍后重试");
        }
    }

    public byte[] exportXlsx(User user) {
        List<FootprintTransferDtos.ExportRow> rows = exportRows(user.getId());
        List<FootprintTransferDtos.ExcelRow> excelRows = rows.stream().map(this::toExcelRow).toList();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        EasyExcel.write(out, FootprintTransferDtos.ExcelRow.class)
                .sheet("footprints")
                .doWrite(excelRows);
        return out.toByteArray();
    }

    public String exportFilename(String username, String format) {
        String safe = username == null ? "user" : username.replaceAll("[^A-Za-z0-9_-]", "_");
        return "footprints-" + safe + "-" + LocalDate.now() + "." + format;
    }

    private List<FootprintTransferDtos.ExportRow> exportRows(Long userId) {
        List<Footprint> footprints = footprintRepository.findByUserIdOrderByVisitedAtAscIdAsc(userId);
        if (footprints.isEmpty()) {
            return List.of();
        }
        Map<Long, List<String>> tags = footprintService.tagNamesByFootprintIds(
                footprints.stream().map(Footprint::getId).toList());
        List<FootprintTransferDtos.ExportRow> rows = new ArrayList<>(footprints.size());
        for (Footprint footprint : footprints) {
            rows.add(FootprintTransferDtos.ExportRow.builder()
                    .tripId(footprint.getTripId())
                    .cityName(footprint.getCityName())
                    .placeName(footprint.getPlaceName())
                    .latitude(footprint.getLatitude())
                    .longitude(footprint.getLongitude())
                    .visitedAt(footprint.getVisitedAt().format(VISITED_AT_FORMAT))
                    .note(footprint.getNote())
                    .province(footprint.getProvince())
                    .district(footprint.getDistrict())
                    .stayDays(footprint.getStayDays())
                    .companions(footprint.getCompanions())
                    .transportMode(footprint.getTransportMode())
                    .perCapitaCost(footprint.getPerCapitaCost())
                    .source(footprint.getSource())
                    .tags(tags.getOrDefault(footprint.getId(), List.of()))
                    .photos(photoMeta(footprint.getId()))
                    .build());
        }
        return rows;
    }

    private List<FootprintTransferDtos.PhotoMeta> photoMeta(Long footprintId) {
        return photoRepository.findByFootprintIdOrderBySortOrderAscIdAsc(footprintId).stream()
                .map(photo -> FootprintTransferDtos.PhotoMeta.builder()
                        .originalName(photo.getOriginalName())
                        .contentType(photo.getContentType())
                        .sizeBytes(photo.getSizeBytes())
                        .sortOrder(photo.getSortOrder())
                        .storageKey(photo.getStoredName())
                        .build())
                .toList();
    }

    private FootprintTransferDtos.ExcelRow toExcelRow(FootprintTransferDtos.ExportRow row) {
        FootprintTransferDtos.ExcelRow excel = new FootprintTransferDtos.ExcelRow();
        excel.setVisitedAt(row.getVisitedAt());
        excel.setPlaceName(row.getPlaceName());
        excel.setCityName(row.getCityName());
        excel.setProvince(row.getProvince());
        excel.setDistrict(row.getDistrict());
        excel.setLatitude(row.getLatitude());
        excel.setLongitude(row.getLongitude());
        excel.setTransportMode(row.getTransportMode());
        excel.setCompanions(row.getCompanions());
        excel.setStayDays(row.getStayDays());
        excel.setPerCapitaCost(row.getPerCapitaCost());
        excel.setNote(row.getNote());
        excel.setTags(row.getTags() == null ? null : String.join(",", row.getTags()));
        excel.setTripId(row.getTripId());
        excel.setSource(row.getSource());
        return excel;
    }

    // ---------- 导入 ----------

    public FootprintTransferDtos.ImportReport importFile(User user, MultipartFile file, String mode) {
        String normalizedMode = normalizeMode(mode);
        if (file == null || file.isEmpty()) {
            throw new BusinessException(400, "请选择要导入的文件");
        }
        if (file.getSize() > MAX_IMPORT_BYTES) {
            throw new BusinessException(400, "导入文件不能超过 10MB");
        }
        String filename = file.getOriginalFilename() == null
                ? ""
                : file.getOriginalFilename().toLowerCase(Locale.ROOT);
        List<FootprintTransferDtos.ExportRow> rows;
        int rowOffset;
        if (filename.endsWith(".json")) {
            rows = readJson(user, file);
            rowOffset = 1;
        } else if (filename.endsWith(".xlsx")) {
            rows = readXlsx(file);
            rowOffset = 2;
        } else {
            throw new BusinessException(400, "仅支持 .json 或 .xlsx 文件");
        }
        if (rows.isEmpty()) {
            throw new BusinessException(400, "文件中没有可导入的足迹");
        }
        if (rows.size() > MAX_IMPORT_ROWS) {
            throw new BusinessException(400, "单次最多导入 " + MAX_IMPORT_ROWS + " 条足迹");
        }
        return apply(user, rows, normalizedMode, rowOffset);
    }

    private String normalizeMode(String mode) {
        String value = mode == null ? MODE_DRYRUN : mode.trim().toLowerCase(Locale.ROOT);
        if (!Set.of(MODE_DRYRUN, MODE_SKIP, MODE_OVERWRITE).contains(value)) {
            throw new BusinessException(400, "mode 只支持 dryrun / skip / overwrite");
        }
        return value;
    }

    private List<FootprintTransferDtos.ExportRow> readJson(User user, MultipartFile file) {
        try (InputStream input = file.getInputStream()) {
            FootprintTransferDtos.ExportBundle bundle =
                    objectMapper.readValue(input, FootprintTransferDtos.ExportBundle.class);
            if (bundle.getFormatVersion() != FootprintTransferDtos.FORMAT_VERSION) {
                throw new BusinessException(400, "不支持的导出格式版本，请使用本系统导出的 JSON");
            }
            if (bundle.getUsername() != null && !bundle.getUsername().equals(user.getUsername())) {
                throw new BusinessException(403, "导出文件属于其他账号，不能导入当前账号");
            }
            return bundle.getFootprints() == null ? List.of() : bundle.getFootprints();
        } catch (BusinessException e) {
            throw e;
        } catch (IOException e) {
            throw new BusinessException(400, "JSON 解析失败，请确认文件来自本系统导出");
        }
    }

    private List<FootprintTransferDtos.ExportRow> readXlsx(MultipartFile file) {
        try (InputStream input = file.getInputStream()) {
            List<FootprintTransferDtos.ExcelRow> excelRows =
                    EasyExcel.read(input).head(FootprintTransferDtos.ExcelRow.class).sheet().doReadSync();
            List<FootprintTransferDtos.ExportRow> rows = new ArrayList<>();
            for (FootprintTransferDtos.ExcelRow excel : excelRows) {
                if (isBlankRow(excel)) {
                    continue;
                }
                rows.add(FootprintTransferDtos.ExportRow.builder()
                        .tripId(excel.getTripId())
                        .cityName(excel.getCityName())
                        .placeName(excel.getPlaceName())
                        .latitude(excel.getLatitude())
                        .longitude(excel.getLongitude())
                        .visitedAt(excel.getVisitedAt())
                        .note(excel.getNote())
                        .province(excel.getProvince())
                        .district(excel.getDistrict())
                        .stayDays(excel.getStayDays())
                        .companions(excel.getCompanions())
                        .transportMode(excel.getTransportMode())
                        .perCapitaCost(excel.getPerCapitaCost())
                        .source(excel.getSource())
                        .tags(parseTags(excel.getTags()))
                        .photos(List.of())
                        .build());
            }
            return rows;
        } catch (IOException e) {
            throw new BusinessException(400, "xlsx 解析失败，请确认文件为 .xlsx 且表头来自本系统导出");
        } catch (RuntimeException e) {
            throw new BusinessException(400, "xlsx 解析失败，请确认文件为 .xlsx 且表头来自本系统导出");
        }
    }

    private static boolean isBlankRow(FootprintTransferDtos.ExcelRow row) {
        return (row.getVisitedAt() == null || row.getVisitedAt().isBlank())
                && (row.getPlaceName() == null || row.getPlaceName().isBlank())
                && (row.getCityName() == null || row.getCityName().isBlank());
    }

    private FootprintTransferDtos.ImportReport apply(
            User user, List<FootprintTransferDtos.ExportRow> rows, String mode, int rowOffset) {
        boolean dryRun = MODE_DRYRUN.equals(mode);
        Map<String, Long> existing = footprintRepository.findByUserIdOrderByVisitedAtAscIdAsc(user.getId())
                .stream()
                .collect(Collectors.toMap(
                        f -> matchKey(f.getVisitedAt(), f.getCityName(), f.getPlaceName()),
                        Footprint::getId,
                        (first, second) -> first));
        List<FootprintTransferDtos.ImportError> errors = new ArrayList<>();
        List<Prepared> prepared = new ArrayList<>();
        for (int index = 0; index < rows.size(); index++) {
            int rowNumber = index + rowOffset;
            try {
                FootprintDtos.FootprintRequest request = toRequest(rows.get(index));
                validate(request, user.getId());
                LocalDateTime visitedAt = FootprintService.parseVisitedAt(request.getVisitedAt(), null);
                if (visitedAt == null) {
                    throw new BusinessException(400, "到访时间不能为空");
                }
                prepared.add(new Prepared(rowNumber, request,
                        matchKey(visitedAt, request.getCityName(), request.getPlaceName())));
            } catch (BusinessException e) {
                errors.add(FootprintTransferDtos.ImportError.builder()
                        .row(rowNumber)
                        .message(e.getMessage())
                        .build());
            }
        }
        if (MODE_OVERWRITE.equals(mode) && !errors.isEmpty()) {
            throw new BusinessException(400, "第 " + errors.get(0).getRow() + " 行："
                    + errors.get(0).getMessage() + "；overwrite 已整体回滚，未写入任何数据");
        }

        int[] counts = new int[3]; // created, updated, skipped
        if (dryRun) {
            // dryrun 按 skip 语义预览：新增 vs 已存在；不写库
            for (Prepared row : prepared) {
                if (existing.containsKey(row.key())) {
                    counts[2]++;
                } else {
                    counts[0]++;
                    existing.put(row.key(), 0L);
                }
            }
        } else if (MODE_OVERWRITE.equals(mode)) {
            applyOverwrite(user, prepared, existing, counts);
        } else {
            applyRowByRow(user, prepared, existing, counts, errors);
        }
        return FootprintTransferDtos.ImportReport.builder()
                .mode(mode)
                .dryRun(dryRun)
                .total(rows.size())
                .created(counts[0])
                .updated(counts[1])
                .skipped(counts[2])
                .errors(errors)
                .build();
    }

    private void applyRowByRow(User user, List<Prepared> prepared, Map<String, Long> existing,
                               int[] counts, List<FootprintTransferDtos.ImportError> errors) {
        for (Prepared row : prepared) {
            if (existing.containsKey(row.key())) {
                counts[2]++;
                continue;
            }
            try {
                FootprintDtos.FootprintResponse created =
                        footprintService.create(user.getId(), row.request());
                existing.put(row.key(), created.getId());
                counts[0]++;
            } catch (BusinessException e) {
                errors.add(FootprintTransferDtos.ImportError.builder()
                        .row(row.rowNumber()).message(e.getMessage()).build());
            } catch (RuntimeException e) {
                errors.add(FootprintTransferDtos.ImportError.builder()
                        .row(row.rowNumber()).message("写入失败：" + e.getMessage()).build());
            }
        }
    }

    private void applyOverwrite(User user, List<Prepared> prepared, Map<String, Long> existing, int[] counts) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        try {
            template.executeWithoutResult(status -> {
                for (Prepared row : prepared) {
                    Long id = existing.get(row.key());
                    if (id == null) {
                        FootprintDtos.FootprintResponse created =
                                footprintService.create(user.getId(), row.request());
                        existing.put(row.key(), created.getId());
                        counts[0]++;
                    } else {
                        footprintService.replaceForImport(id, user.getId(), row.request());
                        counts[1]++;
                    }
                }
            });
        } catch (BusinessException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new BusinessException(400, "导入失败，已整体回滚：" + e.getMessage());
        }
    }

    private FootprintDtos.FootprintRequest toRequest(FootprintTransferDtos.ExportRow row) {
        FootprintDtos.FootprintRequest request = new FootprintDtos.FootprintRequest();
        request.setTripId(row.getTripId());
        request.setCityName(row.getCityName());
        request.setPlaceName(row.getPlaceName());
        request.setLatitude(row.getLatitude());
        request.setLongitude(row.getLongitude());
        request.setVisitedAt(row.getVisitedAt());
        request.setNote(row.getNote());
        request.setProvince(row.getProvince());
        request.setDistrict(row.getDistrict());
        request.setStayDays(row.getStayDays());
        request.setCompanions(row.getCompanions());
        request.setTransportMode(row.getTransportMode());
        request.setPerCapitaCost(row.getPerCapitaCost());
        // 导入一律按完整覆盖处理标签：空 = 清空；不能沿用 update 的「null 不动」语义
        request.setTags(row.getTags() == null ? List.of() : row.getTags());
        return request;
    }

    private void validate(FootprintDtos.FootprintRequest request, Long userId) {
        if (request.getVisitedAt() == null || request.getVisitedAt().isBlank()) {
            throw new BusinessException(400, "到访时间不能为空");
        }
        Set<ConstraintViolation<FootprintDtos.FootprintRequest>> violations = validator.validate(request);
        if (!violations.isEmpty()) {
            String message = violations.stream()
                    .map(ConstraintViolation::getMessage)
                    .sorted()
                    .collect(Collectors.joining("；"));
            throw new BusinessException(400, message);
        }
        footprintService.validateForImport(userId, request);
    }

    private static List<String> parseTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        Set<String> tags = new LinkedHashSet<>();
        for (String part : raw.split("[,，、]")) {
            String tag = part.trim();
            if (!tag.isEmpty()) {
                tags.add(tag);
            }
        }
        return List.copyOf(tags);
    }

    /** 匹配键：到访时间（秒）+ 城市 + 地点，大小写/空白归一；导入的「同一条」按此判定 */
    private static String matchKey(LocalDateTime visitedAt, String cityName, String placeName) {
        return visitedAt.withNano(0) + "|" + normalize(cityName) + "|" + normalize(placeName);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private record Prepared(int rowNumber, FootprintDtos.FootprintRequest request, String key) {
    }
}