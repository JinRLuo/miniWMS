package com.miniwms;

import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;

/** Business API fixtures. Authentication itself is tested through the WeChat endpoints. */
final class TestSessions {
    static MockHttpSession wechat(Accounts accounts, WarehouseDb db, String username) {
        FixtureWeChatConfiguration.bind(accounts, db, username);
        var user = accounts.findByUsername(username);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities()));
        var session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        session.setAttribute(Security.LOGIN_CHANNEL, Security.MINI_PROGRAM);
        return session;
    }

}
