package com.eduai.system.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 题目-学生关联表（多对多中间表，支持一道错题归属多个学生）。
 * <p>
 * {@code question_bank.student_id} 保留为「首学生/兼容字段」，完整归属以本表为准；
 * 老数据无关联行时回退读取 {@code student_id}。
 */
@Data
@Entity
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table(name = "question_student",
        uniqueConstraints = @UniqueConstraint(name = "uk_question_student",
                columnNames = {"question_id", "student_id"}),
        indexes = @Index(name = "idx_qs_student", columnList = "student_id"))
public class QuestionStudent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 题目ID → question_bank.id */
    @Column(name = "question_id", nullable = false)
    private Long questionId;

    /** 学生ID → students.id */
    @Column(name = "student_id", nullable = false)
    private Long studentId;
}
