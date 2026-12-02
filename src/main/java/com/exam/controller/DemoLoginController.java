package com.exam.controller;

import com.exam.common.result.Result;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;

@RestController
@Profile("(dev | demo) & !prod")
public class DemoLoginController {
    private final List<String> users;
    private final String password;

    public DemoLoginController(@Value("${DEMO_LOGIN_USERS:}") String users,
                               @Value("${DEMO_LOGIN_PASSWORD:}") String password) {
        this.users = Arrays.stream(users.split(",")).map(String::strip).filter(s -> !s.isBlank()).toList();
        this.password = password;
    }

    @GetMapping("/api/auth/demo-accounts")
    public ResponseEntity<Result<DemoAccounts>> accounts() {
        List<String> enabled = password.isBlank() ? List.of() : users;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Result.success(new DemoAccounts(enabled, enabled.isEmpty() ? "" : password)));
    }

    public record DemoAccounts(List<String> users, String password) { }
}
