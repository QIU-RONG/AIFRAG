package com.kb.security;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.kb.common.ApiException;
import com.kb.persistence.entity.SysUser;
import com.kb.persistence.mapper.SysUserMapper;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;

@Service
public class AuthService {

    private final SysUserMapper userMapper;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AuthService(SysUserMapper userMapper, JwtService jwtService) {
        this.userMapper = userMapper;
        this.jwtService = jwtService;
    }

    public AuthDtos.AuthView register(AuthDtos.RegisterRequest request) {
        String username = request.username().trim();
        Long count = userMapper.selectCount(new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username));
        if (count != null && count > 0) {
            throw ApiException.conflict("用户名已存在");
        }
        OffsetDateTime now = OffsetDateTime.now();
        SysUser user = new SysUser();
        user.setId(IdWorker.getId());
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setDisplayName(request.displayName() == null || request.displayName().isBlank()
                ? username : request.displayName().trim());
        user.setCreatedAt(now);
        user.setUpdatedAt(now);
        try {
            userMapper.insert(user);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw ApiException.conflict("用户名已存在");
        }
        return issue(user);
    }

    public AuthDtos.AuthView login(AuthDtos.LoginRequest request) {
        SysUser user = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getUsername, request.username().trim()));
        if (user == null || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw ApiException.unauthorized("用户名或密码错误");
        }
        return issue(user);
    }

    public AuthDtos.UserView me(Long userId) {
        SysUser user = userMapper.selectById(userId);
        if (user == null) {
            throw ApiException.unauthorized("用户不存在");
        }
        return new AuthDtos.UserView(user.getId(), user.getUsername(), user.getDisplayName());
    }

    private AuthDtos.AuthView issue(SysUser user) {
        String token = jwtService.issue(user.getId(), user.getUsername());
        return new AuthDtos.AuthView(token, jwtService.getTtlSeconds(),
                new AuthDtos.UserView(user.getId(), user.getUsername(), user.getDisplayName()));
    }
}
