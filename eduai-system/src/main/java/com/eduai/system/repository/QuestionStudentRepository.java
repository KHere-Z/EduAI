package com.eduai.system.repository;

import com.eduai.system.entity.QuestionStudent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

/**
 * 题目-学生关联 Repository
 */
@Repository
public interface QuestionStudentRepository extends JpaRepository<QuestionStudent, Long> {

    /** 按题目查关联学生（按 id 升序，首个学生与 question_bank.student_id 对齐） */
    List<QuestionStudent> findByQuestionIdInOrderByIdAsc(Collection<Long> questionIds);

    /** 删除某题的全部学生关联（更新题目时先清后写） */
    void deleteByQuestionId(Long questionId);

    /** 删除某学生的全部题目关联（管理员删除学生时清理） */
    void deleteByStudentId(Long studentId);

    /** 按学生ID查关联的题目ID（错题列表/老师筛选走 idx_qs_student 索引） */
    @Query("SELECT qs.questionId FROM QuestionStudent qs WHERE qs.studentId = :studentId")
    List<Long> findQuestionIdsByStudentId(@Param("studentId") Long studentId);
}
