package com.eduai.system.service;

import com.eduai.common.storage.CosStorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 题库图片存储 — 把 base64 data URL 落盘为 {@code /uploads/question-images/**} 文件，返回 web URL。
 * <p>
 * 背景：{@code question_bank} 的 {@code original_image_url} / {@code diagram_image_url} /
 * {@code teacher_analysis_image} 三列是 MEDIUMTEXT，历史上直接存 base64 data URL，列表查询时
 * 整列载入堆内存，高并发下是内存/带宽热点。本类在写入侧拦截 base64 并落盘，DB 只存轻量 URL。
 * <p>
 * 读路径无需改动：返回的 {@code /uploads/...} URL 由 WebMvcConfig 静态映射 + Nginx 反代直接
 * 提供给前端 {@code <img src>}；PDF 导出 / AI 识图已能解析 {@code /uploads/...} 路径。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ImageStorageService {

    private final CosStorageService cosStorageService;

    @Value("${eduai.upload.dir:uploads}")
    private String uploadDir;

    /**
     * 若 value 是 base64 data URL（{@code data:image/...;base64,...}）则解码落盘并返回
     * {@code /uploads/question-images/{subDir}/{yyyy-MM-dd}/{uuid}.{ext}}；否则原样返回
     * （已是 URL / 相对路径 / 空串 / null）。落盘失败时回退原值，功能不中断，仅失去性能优化。
     */
    public String persistIfBase64(String value, String subDir) {
        if (value == null || !value.startsWith("data:image/")) {
            return value;
        }
        try {
            int comma = value.indexOf(',');
            if (comma <= 0) {
                return value; // 非标准 data URL，保留原值
            }
            String header = value.substring(0, comma);
            String base64 = value.substring(comma + 1).trim();
            String ext = extractExt(header);
            byte[] bytes = Base64.getDecoder().decode(base64);
            return store(bytes, ext, subDir);
        } catch (Exception e) {
            log.warn("图片落盘失败，保留 base64 原值: {}", e.getMessage());
            return value;
        }
    }

    /**
     * 把「分隔符拼接的多图字符串」逐段过一遍 {@link #persistIfBase64}，再把结果按同一分隔符拼回。
     * <p>
     * 分隔符必须是 base64 字母表外的字符（{@code \n}、{@code ||||} 安全；逗号不安全 ——
     * data URL 头部 {@code data:image/jpeg;base64,} 自带一个逗号）。
     * 已是 URL / 相对路径 / 空串的段会被原样保留；全串不含 base64 时直接返回原值（不拆分、不重排）。
     * 空串 / blank 原样返回（与单值 {@link #persistIfBase64} 的"空串落库为空串"口径一致）。
     */
    public String persistImages(String joined, String delimiter, String subDir) {
        if (joined == null || joined.isBlank() || !joined.contains("data:image/")) {
            return joined;
        }
        return Arrays.stream(joined.split(Pattern.quote(delimiter), -1))
                .map(v -> persistIfBase64(v, subDir))
                .collect(Collectors.joining(delimiter));
    }

    /** 公共存储逻辑：优先 COS，回退本地磁盘 */
    private String store(byte[] bytes, String ext, String subDir) throws java.io.IOException {
        String dateDir = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE);
        String name = UUID.randomUUID().toString() + "." + ext;
        String key = "question-images/" + subDir + "/" + dateDir + "/" + name;

        // 优先上传 COS，图片流量卸载到对象存储，减轻 ECS 带宽
        String cosUrl = cosStorageService.upload(bytes, key);
        if (cosUrl != null) {
            return cosUrl;
        }

        // COS 未配置 / 失败 → 回退本地磁盘
        Path dir = Path.of(uploadDir, "question-images", subDir, dateDir)
                .toAbsolutePath().normalize();
        Files.createDirectories(dir);
        Path target = dir.resolve(name);
        Files.write(target, bytes);

        String url = "/uploads/question-images/" + subDir + "/" + dateDir + "/" + name;
        log.info("图片落盘(本地): {} bytes → {}", bytes.length, url);
        return url;
    }

    /** 从 {@code data:image/xxx;base64} 头提取扩展名 */
    private String extractExt(String header) {
        if (header.contains("image/png")) return "png";
        if (header.contains("image/jpeg") || header.contains("image/jpg")) return "jpg";
        if (header.contains("image/gif")) return "gif";
        if (header.contains("image/webp")) return "webp";
        if (header.contains("image/svg")) return "svg";
        return "png";
    }
}
