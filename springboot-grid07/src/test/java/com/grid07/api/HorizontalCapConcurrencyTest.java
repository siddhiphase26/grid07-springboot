package com.grid07.api;

import com.grid07.api.service.RedisGuardrailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.RedisTemplate;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HorizontalCapConcurrencyTest
 *
 * Fires 200 concurrent requests against the same post and asserts that
 * exactly 100 are accepted and exactly 100 are rejected.
 *
 * Requires a running Redis instance (start with: docker-compose up -d redis).
 */
@SpringBootTest
class HorizontalCapConcurrencyTest {

    @Autowired
    private RedisGuardrailService redisGuardrailService;

    @Autowired
    private RedisTemplate<String, String> redisTemplate;

    private static final Long TEST_POST_ID = 99999L;

    @BeforeEach
    void cleanUp() {
        // Reset the counter before each test
        redisTemplate.delete("post:" + TEST_POST_ID + ":bot_count");
    }

    @Test
    void horizontalCap_shouldStopExactlyAt100_under200ConcurrentRequests() throws InterruptedException {
        int totalRequests = 200;
        AtomicInteger accepted = new AtomicInteger(0);
        AtomicInteger rejected = new AtomicInteger(0);

        ExecutorService executor = Executors.newFixedThreadPool(50);
        CountDownLatch startLatch = new CountDownLatch(1); // all threads start simultaneously
        CountDownLatch doneLatch  = new CountDownLatch(totalRequests);

        for (int i = 0; i < totalRequests; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await(); // wait for the gun
                    boolean allowed = redisGuardrailService.checkAndIncrementBotCount(TEST_POST_ID);
                    if (allowed) accepted.incrementAndGet();
                    else         rejected.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown(); // fire all threads at once
        doneLatch.await();      // wait for all to finish
        executor.shutdown();

        System.out.printf("Accepted: %d | Rejected: %d%n", accepted.get(), rejected.get());

        assertThat(accepted.get()).isEqualTo(100);
        assertThat(rejected.get()).isEqualTo(100);
    }
}
