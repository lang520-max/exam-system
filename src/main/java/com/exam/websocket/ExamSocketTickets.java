package com.exam.websocket;

import com.exam.common.exception.BusinessException;
import org.springframework.stereotype.Component;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class ExamSocketTickets {
    private final ConcurrentHashMap<String, Ticket> tickets = new ConcurrentHashMap<>();

    public synchronized String issue(long examId, long userId, long deadlineMillis) {
        long now = System.currentTimeMillis();
        tickets.values().removeIf(ticket -> ticket.expiresAt() <= now
                || (ticket.examId() == examId && ticket.userId() == userId));
        if (tickets.size() >= 4096) {
            throw new BusinessException(429, "倒计时连接较多，请稍后重试");
        }
        String id = UUID.randomUUID().toString();
        tickets.put(id, new Ticket(examId, userId, deadlineMillis, now + 30_000));
        return id;
    }

    public Ticket consume(String id, long examId, long userId) {
        if (id == null) { return null; }
        Ticket ticket = tickets.remove(id);
        return ticket != null && ticket.examId() == examId && ticket.userId() == userId
                && ticket.expiresAt() > System.currentTimeMillis() ? ticket : null;
    }

    public record Ticket(long examId, long userId, long deadlineMillis, long expiresAt) {}
}
