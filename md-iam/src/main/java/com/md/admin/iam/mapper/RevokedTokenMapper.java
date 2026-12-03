package com.md.admin.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.admin.iam.model.entity.RevokedTokenEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

public interface RevokedTokenMapper extends BaseMapper<RevokedTokenEntity> {

    @Insert("""
            INSERT INTO revoked_token(jti, user_id, expires_at, reason, revoked_at)
            VALUES (#{jti}, #{userId}, #{expiresAt}, #{reason}, #{revokedAt})
            ON DUPLICATE KEY UPDATE reason = VALUES(reason)
            """)
    int upsert(@Param("jti") String jti,
               @Param("userId") Long userId,
               @Param("expiresAt") LocalDateTime expiresAt,
               @Param("reason") String reason,
               @Param("revokedAt") LocalDateTime revokedAt);

    @Select("""
            SELECT jti
            FROM revoked_token
            WHERE expires_at > #{now}
            ORDER BY id DESC
            LIMIT #{limit}
            """)
    List<String> activeJtis(@Param("now") LocalDateTime now, @Param("limit") int limit);
}
