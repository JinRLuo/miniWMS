package com.miniwms;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Role checks run in Spring Security; every warehouse business request also needs a grant. */
@Configuration
class WarehouseAccess implements HandlerInterceptor, WebMvcConfigurer {
    private final WarehouseDb db;

    WarehouseAccess(WarehouseDb db) { this.db = db; }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**")
                .excludePathPatterns("/api/auth/**", "/api/admin/**", "/api/warehouses",
                        "/api/branding", "/api/branding/logo.png",
                        "/api/slots/resolve/*", "/api/slots/*/qrcode");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof Accounts.Principal user) {
            String[] selected = request.getParameterValues("warehouseId");
            long warehouseId = 1;
            if (selected != null) {
                if (selected.length != 1) throw ApiError.bad("请指定一个仓库");
                try { warehouseId = selected[0].isBlank() ? 1 : Long.parseLong(selected[0]); }
                catch (NumberFormatException error) { throw ApiError.bad("仓库编号无效"); }
            }
            db.requireWarehouseAccess(user.id(), warehouseId);
        }
        return true;
    }
}
