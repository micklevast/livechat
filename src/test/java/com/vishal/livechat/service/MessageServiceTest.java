package com.vishal.livechat.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.vishal.livechat.domain.ChatMessage;
import com.vishal.livechat.dto.Dtos.MessageResponse;
import com.vishal.livechat.repo.MessageRepository;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;

@ExtendWith(MockitoExtension.class)
class MessageServiceTest {

    @Mock
    private MessageRepository repository;
    @Mock
    private RoomService rooms;

    private MessageService service;

    @BeforeEach
    void setUp() {
        // maxLength 10, history default 2, history max 3
        service = new MessageService(repository, rooms, new RateLimiter(100, 1_000), 10, 2, 3);
    }

    @Test
    void postTrimsAndSavesTheMessage() {
        when(repository.save(any(ChatMessage.class))).thenAnswer(inv -> inv.getArgument(0));

        MessageResponse response = service.post(1L, "alice", "  hello  ");

        assertThat(response.text()).isEqualTo("hello");
        assertThat(response.sender()).isEqualTo("alice");
        assertThat(response.roomId()).isEqualTo(1L);
    }

    @Test
    void blankMessagesAreRejectedAndNotSaved() {
        assertThatThrownBy(() -> service.post(1L, "alice", "   "))
                .isInstanceOfSatisfying(ChatException.class, e -> assertThat(e.getCode()).isEqualTo("EMPTY_MESSAGE"));
        verify(repository, never()).save(any());
    }

    @Test
    void tooLongMessagesAreRejected() {
        assertThatThrownBy(() -> service.post(1L, "alice", "12345678901"))
                .isInstanceOfSatisfying(ChatException.class, e -> assertThat(e.getCode()).isEqualTo("MESSAGE_TOO_LONG"));
    }

    @Test
    void rateLimitIsEnforced() {
        MessageService strict = new MessageService(repository, rooms, new RateLimiter(1, 60_000), 10, 2, 3);
        when(repository.save(any(ChatMessage.class))).thenAnswer(inv -> inv.getArgument(0));

        strict.post(1L, "alice", "one");

        assertThatThrownBy(() -> strict.post(1L, "alice", "two"))
                .isInstanceOfSatisfying(ChatException.class, e -> assertThat(e.getCode()).isEqualTo("RATE_LIMITED"));
    }

    @Test
    void historyIsReturnedOldestFirstAndLimitIsClamped() {
        ChatMessage newest = new ChatMessage(1L, "bob", "second");
        ChatMessage oldest = new ChatMessage(1L, "alice", "first");
        when(repository.findByRoomIdOrderBySentAtDescIdDesc(any(), any(Pageable.class)))
                .thenReturn(List.of(newest, oldest));   // repository returns newest first

        List<MessageResponse> history = service.history(1L, 999);

        assertThat(history).extracting(MessageResponse::text).containsExactly("first", "second");
        verify(repository).findByRoomIdOrderBySentAtDescIdDesc(any(), org.mockito.ArgumentMatchers.argThat(
                (Pageable p) -> p.getPageSize() == 3));   // 999 clamped to history-max (3)
    }
}
