package com.eduai.system.dto;

import lombok.Data;

/**
 * 老师更新题目 DTO（只传需要更新的字段）
 */
@Data
public class QuestionUpdateDTO {

    /** 题目文字 */
    private String title;

    /** 类型：NEW=新题 / WRONG=错题（null/空白=不修改） */
    private String type;

    /** 错题所属学生ID → students.id（旧字段，兼容） */
    private Long studentId;

    /** 错题所属学生ID列表（提供时整体替换归属；null 时沿用旧单值逻辑） */
    private java.util.List<Long> studentIds;

    /** 正确答案 */
    private String answer;

    /** 关联知识点ID（逗号分隔） */
    private String knowledgePointIds;

    /** 难度：EASY / MEDIUM / HARD */
    private String difficulty;

    /** 年级·学期 */
    private String gradeLevel;

    /** 配图URL */
    private String diagramImageUrl;

    /** 配图状态：NONE / AUTO / MANUAL */
    private String diagramStatus;

    /** 老师文字解析 */
    private String teacherAnalysis;

    /** 老师解析配图 */
    private String teacherAnalysisImage;

    /** 解析配图文件类型 */
    private String teacherAnalysisImageType;

    /** 掌握度：UNMASTERED / FAMILIAR / MASTERED */
    private String mastery;

    /** 是否完成：0=未完成 / 1=已完成 */
    private Boolean completed;

    /** AI错因分析 */
    private String analysis;

    /** AI解题步骤 */
    private String solution;

    /** 错误类型 */
    private String errorType;

    /** 题型 */
    private String questionType;

    /** 共享/私域 */
    private Boolean shared;
}