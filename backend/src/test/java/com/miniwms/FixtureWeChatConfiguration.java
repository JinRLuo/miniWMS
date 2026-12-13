package com.miniwms;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Test classpath only: an isolated upstream identity service for HTTP/Redis regressions. */
@Configuration
@Profile("test-wechat-fixture")
public class FixtureWeChatConfiguration {
    @Bean
    @Primary
    WeChatClient fixtureWeChatClient(Accounts accounts, WarehouseDb db, ObjectMapper json) {
        return new WeChatClient("test-app", "test-secret", json) {
            @Override Identity verify(String code) {
                if (db.jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE username=?", Integer.class, code) > 0)
                    bind(accounts, db, code);
                return new Identity("test-app", code);
            }
            @Override CodeImage webLoginCode(String ticket, String environment) {
                try { return new CodeImage(new QrCodes().png(ticket), "image/png"); }
                catch (Exception error) { throw new IllegalStateException(error); }
            }
            @Override CodeImage slotCode(java.util.UUID token) {
                try { return new CodeImage(new QrCodes().png("https://mp.weixin.qq.com/test/" + token), "image/png"); }
                catch (Exception error) { throw new IllegalStateException(error); }
            }
        };
    }

    static void bind(Accounts accounts, WarehouseDb db, String username) {
        long id = accounts.findByUsername(username).id();
        db.jdbc.update("UPDATE users SET login_provider='WECHAT',employee_name_set=TRUE WHERE id=?", id);
        if (db.jdbc.queryForObject("SELECT COUNT(*) FROM wechat_accounts WHERE user_id=?", Integer.class, id) == 0)
            db.jdbc.update("INSERT INTO wechat_accounts(user_id,app_id,open_id) VALUES(?,?,?)", id,
                    "test-app".getBytes(StandardCharsets.UTF_8), username.getBytes(StandardCharsets.UTF_8));
    }
}
