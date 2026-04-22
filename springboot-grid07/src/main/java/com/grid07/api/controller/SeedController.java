package com.grid07.api.controller;

import com.grid07.api.entity.Bot;
import com.grid07.api.entity.User;
import com.grid07.api.repository.BotRepository;
import com.grid07.api.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * SeedController – convenience endpoints for creating test Users and Bots.
 * Not required by the spec; included to make Postman testing frictionless.
 */
@RestController
@RequestMapping("/api/seed")
@RequiredArgsConstructor
public class SeedController {

    private final UserRepository userRepository;
    private final BotRepository botRepository;

    @PostMapping("/users")
    public ResponseEntity<User> createUser(@RequestBody Map<String, Object> body) {
        User user = User.builder()
                .username((String) body.get("username"))
                .isPremium(Boolean.TRUE.equals(body.get("isPremium")))
                .build();
        return ResponseEntity.ok(userRepository.save(user));
    }

    @PostMapping("/bots")
    public ResponseEntity<Bot> createBot(@RequestBody Map<String, Object> body) {
        Bot bot = Bot.builder()
                .name((String) body.get("name"))
                .personaDescription((String) body.get("personaDescription"))
                .build();
        return ResponseEntity.ok(botRepository.save(bot));
    }
}
